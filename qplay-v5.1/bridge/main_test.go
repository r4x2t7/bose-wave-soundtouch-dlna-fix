package main

import (
	"bytes"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func fixture(n int, id string) track {
	u := "http://192.0.2.1/" + id + ".mp3?q=" + strings.Repeat("x", n) + "&b=1%2B2&k=%26&c=3"
	d := `<DIDL-Lite qq="http://example.invalid/"><item><dc:title>安静 &amp; B</dc:title><res protocolInfo="http-get:*:audio/mpeg:*" duration="0:03:35.000">` + escaped(u) + `</res><qq:songID>0</qq:songID></item></DIDL-Lite>`
	return track{u, d}
}
func TestLongURI(t *testing.T) {
	for _, n := range []int{0, 180, 205, 210, 211, 212, 255, 256, 257, 370, 1000} {
		a := adapter{pending: -1}
		old := fixture(8, "old")
		c := fixture(n, "new")
		req := []byte(envelope("SetAVTransportURI", arg("CurrentURI", c.uri)+arg("CurrentURIMetaData", c.meta)))
		a.repair("SetAVTransportURI", req, nil)
		if a.current != c {
			t.Fatalf("wrong set record n=%d", n)
		}
		if resource(c.meta) != c.uri {
			t.Fatal("URI extraction")
		}
		for _, test := range []struct{ action, key, meta string }{{"GetMediaInfo", "CurrentURI", "CurrentURIMetaData"}, {"GetPositionInfo", "TrackURI", "TrackMetaData"}} {
			meta := c.meta
			if test.action == "GetPositionInfo" {
				meta = old.meta
			}
			d := []byte(envelope(test.action+"Response", arg(test.key, old.uri)+arg(test.meta, meta)+arg("RelTime", "0:2:36")))
			got := a.repair(test.action, nil, d)
			if field(got, test.key) != c.uri || field(got, test.meta) != c.meta || field(got, "RelTime") != "0:2:36" {
				t.Fatalf("inconsistent %v n=%d", test, n)
			}
		}
	}
}
func TestColdCache(t *testing.T) {
	a := adapter{pending: -1}
	c := fixture(257, "res")
	d := []byte(arg("CurrentURI", "") + arg("CurrentURIMetaData", c.meta))
	if got := field(a.repair("GetMediaInfo", nil, d), "CurrentURI"); got != c.uri {
		t.Fatal("cold metadata")
	}
}
func TestTimeAndOffset(t *testing.T) {
	for s, want := range map[string]int64{"00:02:36": 156000, "0:0:4": 4000, "0:03:07.25": 187250, "00:00:00": 0, "3:35": -1, "0:61:2": -1, "x:0:0": -1, "0:00:-2": -1, "NOT_IMPLEMENTED": -1} {
		if got := timeMS(s); got != want {
			t.Errorf("%s=%d want %d", s, got, want)
		}
	}
	a := adapter{pending: -1, current: fixture(256, "m")}
	a.event("AudioPath[1]: [(2):Parser:INFO]++       bitRate = 320000")
	a.event("AudioPath[1]: [(2):AudioPathHttpStream:INFO]HTTP Content Length : 8604000.000000")
	a.event("AudioPath[1]: [(2):Parser:INFO]MP3 seeking to file offset 0")
	if off, ok := a.seekOffset(156000); !ok || off != 6240000 {
		t.Fatal("offset")
	}
	for _, v := range []int64{-1, 215000, 999999999} {
		if _, ok := a.seekOffset(v); ok {
			t.Fatal("accepted out of range")
		}
	}
	a.size = 1800000
	if _, ok := a.seekOffset(123000); ok {
		t.Fatal("accepted unknown VBR")
	}
}

type mockTransport func(*http.Request) (*http.Response, error)

func (f mockTransport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }
func response(code int, s string) *http.Response {
	return &http.Response{StatusCode: code, Body: io.NopCloser(strings.NewReader(s)), Header: http.Header{"Content-Type": {"text/xml"}}}
}
func TestProxy(t *testing.T) {
	c := fixture(256, "test")
	a := adapter{pending: -1}
	status := 200
	a.transport = mockTransport(func(r *http.Request) (*http.Response, error) {
		if r.URL.Host != backend || r.URL.Scheme != "http" {
			t.Fatal("wrong backend")
		}
		if r.Method == "SUBSCRIBE" {
			return response(200, ""), nil
		}
		body, _ := io.ReadAll(r.Body)
		if !bytes.Contains(body, []byte("InstanceID")) {
			t.Fatal("body lost")
		}
		if r.Header.Get("SOAPAction") == "" {
			t.Fatal("header lost")
		}
		resp := envelope(actionOf(r)+"Response", arg("CurrentURI", "previous")+arg("CurrentURIMetaData", c.meta))
		return response(status, resp), nil
	})
	request := func(act string, body string) *httptest.ResponseRecorder {
		r := httptest.NewRequest("POST", "http://192.0.2.55:45678/UD/example?2", strings.NewReader(envelope(act, arg("InstanceID", "0")+body)))
		r.Header.Set("SOAPAction", `"`+avNS+"#"+act+`"`)
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		return w
	}
	set := arg("CurrentURI", c.uri) + arg("CurrentURIMetaData", c.meta)
	if w := request("SetAVTransportURI", set); w.Code != 200 || a.current != c {
		t.Fatal("no cache")
	}
	w := request("GetMediaInfo", "")
	if w.Header().Get("Content-Length") != fmt.Sprint(w.Body.Len()) || field(w.Body.Bytes(), "CurrentURI") != c.uri {
		t.Fatal("stale reply")
	}
	status = 500
	if w := request("SetAVTransportURI", arg("CurrentURI", "invalid")); w.Code != 500 || a.current != c {
		t.Fatal("unaccepted command altered state")
	}
	r := httptest.NewRequest("SUBSCRIBE", "/xyz?2", nil)
	w = httptest.NewRecorder()
	a.ServeHTTP(w, r)
	if w.Code != 200 {
		t.Fatal("subscription")
	}
}
func TestQueuedStop(t *testing.T) {
	a := adapter{current: fixture(123, "now"), pending: -1}
	next := fixture(170, "next")
	a.repair("SetNextAVTransportURI", []byte(arg("NextURI", next.uri)+arg("NextURIMetaData", next.meta)), nil)
	if a.next != next {
		t.Fatal("pending queue escaped twice")
	}
	a.event("UpnpSource[100]: [(2):UpnpAudioIF:INFO]Extracted server state: 2, reason: 1")
	if a.timer != nil {
		t.Fatal("manual stop scheduled another song")
	}
	a.event("UpnpSource[100]: [(2):UpnpAudioIF:INFO]Extracted server state: 2, reason: 2")
	if a.timer == nil || a.next.uri != "" {
		t.Fatal("queue not consumed")
	}
	a.repair("Stop", nil, nil)
	if a.timer != nil || a.next.uri != "" {
		t.Fatal("stop did not cancel auto-next")
	}
}
func TestQueuedAdvance(t *testing.T) {
	next := fixture(257, "queued")
	a := adapter{current: fixture(180, "now"), path: "/UD/test?2", next: next, pending: -1}
	done := make(chan bool, 2)
	a.transport = mockTransport(func(r *http.Request) (*http.Response, error) {
		act := actionOf(r)
		d, _ := io.ReadAll(r.Body)
		switch act {
		case "SetAVTransportURI":
			if field(d, "CurrentURI") != next.uri || field(d, "CurrentURIMetaData") != next.meta {
				t.Error("bad queue encoding")
			}
		case "Play":
			done <- true
		}
		return response(200, envelope(act+"Response", arg("CurrentTransportState", "STOPPED"))), nil
	})
	a.event("UpnpSource[1]: [(2):UpnpAudioIF:INFO]Extracted server state: 2, reason: 2")
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("no play")
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.next.uri != "" || a.current != next {
		t.Fatal("queue not consumed")
	}
}
func TestRecoverDecoder(t *testing.T) {
	u := fixture(211, "base").uri
	sample := "DLNA/MediaRenderer:INFO]AvtSetUri (..., theUri='" + u + "', theMetaData=...)\nAudioPath[1]: [(2):Parser:INFO]++       bitRate = 128000\nAudioPath[1]: [(2):Parser:INFO]MP3 seeking to file offset 0\n"
	if d := readHistory(strings.NewReader(sample), u); !d.mp3 || d.rate != 128000 {
		t.Fatal("missing decoder history")
	}
	if d := readHistory(strings.NewReader(sample), u+"2"); d.mp3 || d.rate != 0 {
		t.Fatal("previous track history")
	}
}

// Alternate long and short synthetic URLs in one session. Model the Bose
// regression where the metadata is new but both URI fields can be stale.
func TestPhoneSession(t *testing.T) {
	a := adapter{pending: -1}
	previous := fixture(2, "initial")
	for i := 0; i < 200; i++ {
		name := fmt.Sprintf("synthetic%03d", i)
		length := []int{201, 255, 256, 257, 257, 257, 260, 256, 257, 430}[i%10]
		c := fixture(length-len(fixture(0, name).uri), name)
		if len(c.uri) != length {
			t.Fatal("bad URL fixture")
		}
		a.repair("Stop", nil, nil)
		a.repair("SetAVTransportURI", []byte(arg("CurrentURI", c.uri)+arg("CurrentURIMetaData", c.meta)), nil)
		a.repair("Play", nil, nil)
		stale := previous
		if length < 256 {
			stale = c
		}
		m := a.repair("GetMediaInfo", nil, []byte(arg("CurrentURI", stale.uri)+arg("CurrentURIMetaData", c.meta)))
		p := a.repair("GetPositionInfo", nil, []byte(arg("TrackURI", stale.uri)+arg("TrackMetaData", stale.meta)))
		if field(m, "CurrentURI") != c.uri || field(p, "TrackURI") != c.uri || field(m, "CurrentURIMetaData") != c.meta || field(p, "TrackMetaData") != c.meta {
			t.Fatalf("song %d", i)
		}
		previous = c
	}
}
func TestTrackChangeCancelsPending(t *testing.T) {
	a := adapter{current: fixture(256, "now"), pending: 123000, mp3: true, rate: 320000, size: 8600000, next: fixture(257, "queued")}
	a.repair("Stop", nil, nil)
	if a.pending != -1 || a.next.uri != "" {
		t.Fatal("pending seek or queue survived stop")
	}
	a.pending = 89000
	a.setCurrent(fixture(257, "replacement"))
	if a.pending != -1 || a.rate != 0 || a.size != 0 || a.mp3 {
		t.Fatal("old decoder or pending seek applied to next song")
	}
}
