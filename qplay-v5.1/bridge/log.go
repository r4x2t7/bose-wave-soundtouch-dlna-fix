package main

import "os"

// No track names or signed URLs are logged. Both files live in tmpfs.
// log.Logger serializes Write calls.
type shortLog struct{ path string }

func (b *shortLog) Write(p []byte) (int, error) {
	if info, e := os.Stat(b.path); e == nil && info.Size()+int64(len(p)) > 32768 {
		if e = os.Rename(b.path, b.path+".1"); e != nil {
			return 0, e
		}
	}
	f, e := os.OpenFile(b.path, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0600)
	if e != nil {
		return 0, e
	}
	defer f.Close()
	return f.Write(p)
}
