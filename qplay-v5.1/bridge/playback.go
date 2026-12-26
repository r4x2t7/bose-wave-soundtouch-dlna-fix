package main

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"time"
)

const avNS = "urn:schemas-upnp-org:service:AVTransport:1"
const offsetPath = "/tmp/qplay_fix/offset"

func escaped(s string) string { var b bytes.Buffer; xml.EscapeText(&b, []byte(s)); return b.String() }
func arg(k, v string) string  { return "<" + k + ">" + escaped(v) + "</" + k + ">" }
func envelope(action, body string) string {
	return `<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:` + action + ` xmlns:u="` + avNS + `">` + body + "</u:" + action + "></s:Body></s:Envelope>"
}
func (a *adapter) soap(action, body string) ([]byte, error) {
	if a.path == "" {
		return nil, errors.New("no service")
	}
	request, err := http.NewRequest("POST", "http://"+backend+a.path, strings.NewReader(envelope(action, "<InstanceID>0</InstanceID>"+body)))
	if err != nil {
		return nil, err
	}
	request.Header.Set("SOAPAction", `"`+avNS+"#"+action+`"`)
	request.Header.Set("Content-Type", `text/xml; charset="utf-8"`)
	request.Close = true
	r, err := a.transport.RoundTrip(request)
	if err != nil {
		return nil, err
	}
	defer r.Body.Close()
	b, err := io.ReadAll(io.LimitReader(r.Body, capBody+1))
	if err != nil || len(b) > capBody || r.StatusCode != 200 || !bytes.Contains(b, []byte(action+"Response")) {
		return nil, errors.New("native " + action + " failed")
	}
	return b, nil
}
func (a *adapter) state() string {
	b, _ := a.soap("GetTransportInfo", "")
	return field(b, "CurrentTransportState")
}

func timeMS(s string) int64 {
	p := strings.Split(s, ":")
	if len(p) != 3 {
		return -1
	}
	sec, frac, _ := strings.Cut(p[2], ".")
	p[2] = sec
	var total int64
	for i, k := range p {
		if k == "" || len(k) > 3 || strings.Trim(k, "0123456789") != "" {
			return -1
		}
		n, _ := strconv.Atoi(k)
		if i > 0 && n > 59 {
			return -1
		}
		total = total*60 + int64(n)
	}
	if len(frac) > 9 || strings.Trim(frac, "0123456789") != "" {
		return -1
	}
	ms, _ := strconv.Atoi((frac + "000")[:3])
	return total*1000 + int64(ms)
}
func duration(meta string) int64 {
	_, v, ok := strings.Cut(meta, `duration="`)
	if !ok {
		return -1
	}
	s, _, _ := strings.Cut(v, `"`)
	return timeMS(s)
}
func clockString(ms int64) string {
	return fmt.Sprintf("%d:%02d:%02d", ms/3600000, ms/60000%60, ms/1000%60)
}
func webURI(s string) bool {
	return strings.HasPrefix(s, "http://") || strings.HasPrefix(s, "https://")
}
func (a *adapter) invalidate() {
	a.serial++
	if a.timer != nil {
		a.timer.Stop()
		a.timer = nil
	}
	a.pending = -1
}
func (a *adapter) setCurrent(t track) {
	a.invalidate()
	a.current = t
	a.next = track{}
	a.rate = 0
	a.size = 0
	a.mp3 = false
	a.started = time.Now()
	a.lastSeekAt = time.Time{}
}
func (a *adapter) load(t track, off, ms int64) error {
	if !webURI(t.uri) {
		return errors.New("unsupported URI")
	}
	if ms > 0 {
		if err := publish(off, ms); err != nil {
			return err
		}
		defer os.Remove(offsetPath)
	}
	_, err := a.soap("SetAVTransportURI", arg("CurrentURI", t.uri)+arg("CurrentURIMetaData", t.meta))
	return err
}
func publish(off, ms int64) error {
	if off < 0 || ms < 0 || off > 0x7fffffff || ms > 0x7fffffff {
		return errors.New("offset range")
	}
	var p [8]byte
	binary.LittleEndian.PutUint32(p[:], uint32(off))
	binary.LittleEndian.PutUint32(p[4:], uint32(ms))
	tmp := offsetPath + ".new"
	if err := os.WriteFile(tmp, p[:], 0600); err != nil {
		return err
	}
	return os.Rename(tmp, offsetPath)
}
func (a *adapter) seekOffset(ms int64) (int64, bool) {
	dur := duration(a.current.meta)
	if !a.mp3 || !webURI(a.current.uri) || ms < 0 || dur < 2000 || ms >= dur || ms > 0x7fffffff {
		return 0, false
	}
	// Skip VBR/unsupported formats instead of seeking to an unrelated frame.
	if a.rate < 32000 || a.rate > 320000 {
		return 0, false
	}
	if a.size > 0 {
		delta := a.size - a.rate*dur/8000
		if delta < -a.rate/4 || delta > a.rate/4+131072 {
			return 0, false
		}
	}
	off := ms * a.rate / 8000
	if off > 0x7fffffff || (a.size > 0 && off >= a.size) {
		return 0, false
	}
	return off, true
}
func (a *adapter) startAt(ms int64) error {
	off, ok := a.seekOffset(ms)
	if !ok {
		return errors.New("format not supported")
	}
	if ms > 0 && !a.seekReady() {
		return errors.New("no native support")
	}
	// Old APServer refuses SetURL while playing. Stop completes locally in a
	// few ms. Keep the same item and let APServer do the original HTTP range.
	if _, err := a.soap("Stop", ""); err != nil {
		return err
	}
	time.Sleep(95 * time.Millisecond)
	if err := a.load(a.current, off, ms); err != nil {
		return err
	}
	if _, err := a.soap("Play", "<Speed>1</Speed>"); err != nil {
		return err
	}
	a.started = time.Now().Add(-time.Duration(ms) * time.Millisecond)
	a.lastSeek = ms
	a.lastSeekAt = time.Now()
	log.Printf("seek target_ms=%d byte=%d", ms, off)
	return nil
}
func (a *adapter) seekReady() bool {
	info, err := os.Stat("/tmp/qplay_fix/native.ok")
	return err == nil && info.Mode().IsRegular()
}
func (a *adapter) scheduleSeek(req []byte) bool {
	unit := field(req, "Unit")
	if unit != "REL_TIME" && unit != "ABS_TIME" {
		return false
	}
	ms := timeMS(field(req, "Target"))
	log.Printf("seek request_ms=%d", ms)
	if a.lastSeek == ms && time.Since(a.lastSeekAt) < 1700*time.Millisecond && a.pending < 0 {
		a.invalidate()
		return true
	}
	if ms == 0 && time.Since(a.started) < 2*time.Second {
		a.invalidate()
		return true
	}
	if !a.seekReady() {
		return false
	}
	if _, ok := a.seekOffset(ms); !ok {
		if time.Since(a.started) > 4*time.Second || ms < 0 || ms >= duration(a.current.meta) || !strings.Contains(a.current.meta, "audio/mpeg") {
			log.Print("seek unavailable")
			return false
		}
	}
	a.invalidate()
	serial := a.serial
	a.timer = time.AfterFunc(350*time.Millisecond, func() {
		a.mu.Lock()
		defer a.mu.Unlock()
		if serial != a.serial {
			return
		}
		if _, ok := a.seekOffset(ms); !ok {
			log.Print("seek skipped: no decoder data")
			return
		}
		switch a.state() {
		case "PAUSED_PLAYBACK":
			a.pending = ms
			log.Print("seek pending resume")
		case "PLAYING", "TRANSITIONING":
			if err := a.startAt(ms); err != nil {
				log.Print("seek failed")
			}
		}
	})
	return true
}
func (a *adapter) endOfTrack() {
	// Only a real end-of-track event may consume an explicitly queued NextURI.
	// A phone sending Stop/Set/Play wins during the grace interval.
	if time.Since(a.started) < 1500*time.Millisecond && duration(a.current.meta) > 2000 {
		return
	}
	a.invalidate()
	n := a.next
	if !webURI(n.uri) || n.uri == a.current.uri {
		return
	}
	a.next = track{}
	serial := a.serial
	a.timer = time.AfterFunc(650*time.Millisecond, func() {
		a.mu.Lock()
		defer a.mu.Unlock()
		if serial != a.serial || a.state() != "STOPPED" {
			return
		}
		if _, err := a.soap("SetNextAVTransportURI", "<NextURI></NextURI><NextURIMetaData></NextURIMetaData>"); err != nil {
			return
		}
		a.setCurrent(n)
		if err := a.load(n, 0, 0); err != nil {
			log.Print("next selection failed")
			return
		}
		if _, err := a.soap("Play", "<Speed>1</Speed>"); err != nil {
			log.Print("next play failed")
			return
		}
		log.Print("queued next started")
	})
}
func (a *adapter) event(line string) {
	var k string
	var v int64
	switch {
	case strings.Contains(line, "UpnpSource[") && strings.Contains(line, "UpnpAudioIF:INFO]Extracted server state: 2, reason: 2"):
		k = "end"
	case strings.Contains(line, "AudioPath[") && strings.Contains(line, "Parser:INFO]MP3 seeking to file offset "):
		k = "mp3"
	case strings.Contains(line, "AudioPath[") && strings.Contains(line, "Parser:INFO]") && strings.Contains(line, "bitRate = "):
		k = "rate"
		_, s, _ := strings.Cut(line, "bitRate = ")
		v, _ = strconv.ParseInt(strings.TrimSpace(s), 10, 32)
	case strings.Contains(line, "AudioPath[") && strings.Contains(line, "AudioPathHttpStream:INFO]HTTP Content Length : "):
		k = "size"
		_, s, _ := strings.Cut(line, "Content Length : ")
		s, _, _ = strings.Cut(s, ".")
		v, _ = strconv.ParseInt(s, 10, 32)
	default:
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	switch k {
	case "end":
		log.Print("end of track")
		a.endOfTrack()
	case "mp3":
		a.mp3 = true
	case "rate":
		a.rate = v
	case "size":
		if v > 0 && a.size == 0 {
			a.size = v
		}
	}
}
func (a *adapter) watch() {
	for {
		c := exec.Command("/sbin/logread", "-f")
		stopWithParent(c)
		pipe, err := c.StdoutPipe()
		if err == nil && c.Start() == nil {
			scanner := bufio.NewScanner(pipe)
			for scanner.Scan() {
				a.event(scanner.Text())
			}
			pipe.Close()
			_ = c.Wait()
		}
		time.Sleep(3 * time.Second)
	}
}
func answer(w http.ResponseWriter, act string) {
	w.Header().Set("Content-Type", `text/xml; charset="utf-8"`)
	w.Header().Set("Connection", "close")
	io.WriteString(w, envelope(act+"Response", ""))
}
