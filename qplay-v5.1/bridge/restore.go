package main

import (
	"bufio"
	"io"
	"os/exec"
	"strings"
)

// Obtain decoder characteristics after a service restart, without storing
// media addresses. The cached bytes belong to the native player, not this task.
func (a *adapter) recoverDecoder() {
	if !webURI(a.current.uri) {
		return
	}
	want := a.current.uri
	go func() {
		c := exec.Command("/sbin/logread")
		rd, err := c.StdoutPipe()
		if err != nil || c.Start() != nil {
			return
		}
		hist := readHistory(rd, want)
		rd.Close()
		_ = c.Wait()
		if hist.mp3 && hist.rate > 0 {
			a.mu.Lock()
			defer a.mu.Unlock()
			if a.current.uri == want && !a.mp3 {
				a.mp3 = true
				a.rate = hist.rate
				a.size = hist.size
			}
		}
	}()
}
func readHistory(rd io.Reader, want string) *adapter {
	scan := bufio.NewScanner(rd)
	hist := &adapter{}
	active := false
	for scan.Scan() {
		s := scan.Text()
		if strings.Contains(s, "DLNA/MediaRenderer:INFO]AvtSetUri ") {
			active = strings.Contains(s, "theUri='"+want+"'")
			hist = &adapter{}
		} else if active && strings.Contains(s, "AudioPath[") && !strings.Contains(s, "UpnpSource[") {
			hist.event(s)
		}
	}
	return hist
}
