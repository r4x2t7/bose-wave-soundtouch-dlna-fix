// Wave SoundTouch 7.2.21. Internal AVTransport compatibility adapter.
// SOAP goes only to this speaker's own UPnP server. The media stream stays on
// its original path; never open a track, artwork, or controller URL here.
package main

import (
	"bytes"
	"encoding/xml"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

const backend = "127.0.0.1:45678"
const capBody = 96 * 1024

var inflight = make(chan struct{}, 12)

// Operate on the outer XML, never parse QQ's DIDL as SOAP (its qq: prefix may
// be undeclared). Decode a field once per XML layer and preserve URI octets.
func field(data []byte, name string) string {
	start := bytes.Index(data, []byte("<"+name+">"))
	if start < 0 {
		return ""
	}
	end := bytes.Index(data[start:], []byte("</"+name+">"))
	if end < 0 {
		return ""
	}
	var result string
	if xml.Unmarshal(data[start:start+end+len(name)+3], &result) != nil {
		return ""
	}
	return result
}
func replace(data []byte, name, value string) []byte {
	start := bytes.Index(data, []byte("<"+name+">"))
	if start < 0 {
		return data
	}
	start += len(name) + 2
	end := bytes.Index(data[start:], []byte("</"+name+">"))
	if end < 0 {
		return data
	}
	var out bytes.Buffer
	out.Write(data[:start])
	xml.EscapeText(&out, []byte(value))
	out.Write(data[start+end:])
	return out.Bytes()
}
func resource(meta string) string {
	at := strings.Index(meta, "<res ")
	if at < 0 {
		return ""
	}
	b := strings.Index(meta[at:], ">")
	if b < 0 {
		return ""
	}
	e := strings.Index(meta[at+b:], "</res>")
	if e <= 1 {
		return ""
	}
	return field([]byte("<x>"+meta[at+b+1:at+b+e]+"</x>"), "x")
}

type track struct{ uri, meta string }
type adapter struct {
	mu                            sync.Mutex
	current, next                 track
	path                          string
	rate, size, pending, lastSeek int64
	lastSeekAt                    time.Time
	mp3                           bool
	serial                        uint64
	timer                         *time.Timer
	started                       time.Time
	transport                     http.RoundTripper
}

func (a *adapter) repair(action string, request, data []byte) []byte {
	switch action {
	case "SetAVTransportURI":
		a.setCurrent(track{field(request, "CurrentURI"), field(request, "CurrentURIMetaData")})
		log.Printf("set bytes=%d", len(a.current.uri))
	case "SetNextAVTransportURI":
		a.next = track{field(request, "NextURI"), field(request, "NextURIMetaData")}
	case "Stop":
		a.invalidate()
		a.next = track{}
	case "Pause":
		if a.pending < 0 {
			a.invalidate()
		}
	case "GetMediaInfo":
		meta := field(data, "CurrentURIMetaData")
		if meta != "" && a.current.uri == "" {
			if u := resource(meta); strings.HasPrefix(u, "http://") || strings.HasPrefix(u, "https://") {
				a.setCurrent(track{u, meta})
				if a.path != "" {
					a.recoverDecoder()
				}
			}
		}
		if a.current.uri != "" && field(data, "CurrentURI") != a.current.uri {
			data = replace(data, "CurrentURI", a.current.uri)
			log.Print("corrected CurrentURI")
		}
	case "GetPositionInfo":
		if a.pending >= 0 {
			data = replace(data, "RelTime", clockString(a.pending))
			data = replace(data, "AbsTime", clockString(a.pending))
		}
		if a.current.uri != "" && field(data, "TrackURI") != a.current.uri {
			data = replace(data, "TrackURI", a.current.uri)
			if a.current.meta != "" {
				data = replace(data, "TrackMetaData", a.current.meta)
			}
			log.Print("corrected TrackURI")
		}
	}
	return data
}
func actionOf(r *http.Request) string {
	s := strings.Trim(strings.TrimSpace(r.Header.Get("SOAPACTION")), "\"")
	const prefix = "urn:schemas-upnp-org:service:AVTransport:1#"
	if r.Method != "POST" || !strings.HasPrefix(s, prefix) {
		return ""
	}
	return s[len(prefix):]
}
func strip(h http.Header) {
	for _, k := range []string{"Connection", "Proxy-Connection", "Keep-Alive", "Transfer-Encoding", "Upgrade", "Trailer", "Expect", "Accept-Encoding", "Proxy-Authorization", "Proxy-Authenticate"} {
		h.Del(k)
	}
}
func (a *adapter) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	select {
	case inflight <- struct{}{}:
		defer func() { <-inflight }()
	default:
		http.Error(w, "busy", 503)
		return
	}
	if r.Method != "GET" && r.Method != "HEAD" && r.Method != "POST" && r.Method != "SUBSCRIBE" && r.Method != "UNSUBSCRIBE" {
		http.Error(w, "method", 405)
		return
	}
	req, err := io.ReadAll(io.LimitReader(r.Body, capBody+1))
	if err != nil || len(req) > capBody {
		http.Error(w, "request", 413)
		return
	}
	act := actionOf(r)
	if act != "" && strings.HasPrefix(r.URL.Path, "/UD/") && r.URL.RawQuery == "2" && len(r.URL.Path) < 100 {
		a.mu.Lock()
		defer a.mu.Unlock()
		a.path = r.URL.RequestURI()
		if (act == "GetPositionInfo" || act == "Seek") && a.current.uri == "" {
			if m, e := a.soap("GetMediaInfo", ""); e == nil {
				a.repair("GetMediaInfo", nil, m)
			}
		}
		if act == "Seek" && a.scheduleSeek(req) {
			answer(w, "Seek")
			return
		}
		if act == "Play" && a.pending >= 0 {
			ms := a.pending
			a.invalidate()
			if e := a.startAt(ms); e == nil {
				answer(w, "Play")
				return
			}
		}
	} else {
		act = ""
	}

	b := r.Clone(r.Context())
	b.URL.Scheme = "http"
	b.URL.Host = backend
	b.URL.User = nil
	b.RequestURI = ""
	b.Close = true
	b.TransferEncoding = nil
	b.Trailer = nil
	b.Body = http.NoBody
	if len(req) > 0 {
		b.Body = io.NopCloser(bytes.NewReader(req))
	}
	b.ContentLength = int64(len(req))
	strip(b.Header)
	res, err := a.transport.RoundTrip(b)
	if err != nil {
		log.Print("backend unavailable")
		http.Error(w, "backend", 502)
		return
	}
	defer res.Body.Close()
	d, err := io.ReadAll(io.LimitReader(res.Body, capBody+1))
	if err != nil || len(d) > capBody {
		http.Error(w, "response", 502)
		return
	}
	if res.StatusCode == 200 && act != "" && bytes.Contains(d, []byte(act+"Response")) {
		d = a.repair(act, req, d)
	}
	strip(res.Header)
	for k, v := range res.Header {
		w.Header()[k] = v
	}
	if r.Method != "HEAD" {
		w.Header().Set("Content-Length", strconv.Itoa(len(d)))
	}
	w.Header().Set("Connection", "close")
	w.WriteHeader(res.StatusCode)
	if r.Method != "HEAD" {
		w.Write(d)
	}
}
func main() {
	if len(os.Args) != 2 || net.ParseIP(os.Args[1]).To4() == nil {
		os.Exit(2)
	}
	addr := os.Args[1] + ":18093"
	t := &http.Transport{DisableKeepAlives: true, DisableCompression: true, DialContext: (&net.Dialer{Timeout: 2 * time.Second}).DialContext, ResponseHeaderTimeout: 13 * time.Second}
	a := &adapter{transport: t, pending: -1}
	log.SetOutput(&shortLog{path: "/tmp/qplay_fix/status.log"})
	go a.watch()
	srv := http.Server{Addr: addr, Handler: a, ReadTimeout: 5 * time.Second, WriteTimeout: 16 * time.Second, MaxHeaderBytes: 12 * 1024, ErrorLog: log.New(io.Discard, "", 0)}
	srv.SetKeepAlivesEnabled(false)
	l, err := net.Listen("tcp4", addr)
	if err != nil {
		log.Fatal("listen failed")
	}
	fmt.Println("ready")
	log.Fatal(srv.Serve(l))
}
