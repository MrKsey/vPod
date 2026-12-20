// Package logbuf is a ring buffer of diagnostic log lines. It never stores
// secrets: registered secret values are replaced with "***", and key/value
// pairs that look like credentials are masked.
package logbuf

import (
	"fmt"
	"regexp"
	"strings"
	"sync"
	"time"
)

// Line is one log record returned by logs.drain.
type Line struct {
	Seq     int64  `json:"seq"`
	TsMs    int64  `json:"tsMs"`
	Level   string `json:"level"`
	Message string `json:"message"`
}

// Buffer is a fixed-size ring buffer of log lines.
type Buffer struct {
	mu      sync.Mutex
	max     int
	lines   []Line
	nextSeq int64
	secrets map[string]struct{}
}

var secretKVRe = regexp.MustCompile(`(?i)(password|passwd|pwd|secret|token|cookie|vmware_soap_session|authorization)("?\s*[=:]\s*)("[^"]*"|[^\s,;}&]+)`)

// Sanitize masks credential-looking key/value pairs.
func Sanitize(s string) string {
	return secretKVRe.ReplaceAllString(s, "${1}${2}***")
}

// New creates a buffer that keeps at most max lines.
func New(max int) *Buffer {
	if max <= 0 {
		max = 500
	}
	return &Buffer{max: max, lines: make([]Line, 0, max), secrets: map[string]struct{}{}}
}

var defaultBuf = New(500)

// Default returns the process-wide buffer.
func Default() *Buffer { return defaultBuf }

// SetMax changes the capacity of the default buffer.
func SetMax(max int) {
	if max <= 0 {
		max = 500
	}
	defaultBuf.mu.Lock()
	defer defaultBuf.mu.Unlock()
	defaultBuf.max = max
	if len(defaultBuf.lines) > max {
		defaultBuf.lines = append([]Line(nil), defaultBuf.lines[len(defaultBuf.lines)-max:]...)
	}
}

// AddSecret registers a value (for example a password) that must never
// appear in log lines.
func (b *Buffer) AddSecret(s string) {
	if len(s) < 4 {
		return
	}
	b.mu.Lock()
	b.secrets[s] = struct{}{}
	b.mu.Unlock()
}

// RemoveSecret unregisters a secret value.
func (b *Buffer) RemoveSecret(s string) {
	b.mu.Lock()
	delete(b.secrets, s)
	b.mu.Unlock()
}

func (b *Buffer) add(level, msg string) {
	msg = Sanitize(msg)
	b.mu.Lock()
	for sec := range b.secrets {
		if sec != "" {
			msg = strings.ReplaceAll(msg, sec, "***")
		}
	}
	b.nextSeq++
	b.lines = append(b.lines, Line{Seq: b.nextSeq, TsMs: time.Now().UnixMilli(), Level: level, Message: msg})
	if len(b.lines) > b.max {
		b.lines = append([]Line(nil), b.lines[len(b.lines)-b.max:]...)
	}
	b.mu.Unlock()
}

// Info appends an informational line.
func (b *Buffer) Info(format string, args ...any) {
	b.add("info", fmt.Sprintf(format, args...))
}

// Warn appends a warning line.
func (b *Buffer) Warn(format string, args ...any) {
	b.add("warn", fmt.Sprintf(format, args...))
}

// Error appends an error line.
func (b *Buffer) Error(format string, args ...any) {
	b.add("error", fmt.Sprintf(format, args...))
}

// Drain returns lines with Seq greater than sinceSeq and the last issued
// sequence number.
func (b *Buffer) Drain(sinceSeq int64) ([]Line, int64) {
	b.mu.Lock()
	defer b.mu.Unlock()
	out := make([]Line, 0)
	for _, l := range b.lines {
		if l.Seq > sinceSeq {
			out = append(out, l)
		}
	}
	return out, b.nextSeq
}
