// Package mobile is the only package exported through gomobile. It exposes
// four functions: Init, Call, Cancel and Version. Only string and error cross
// the language boundary.
package mobile

import (
	"encoding/json"
	"strings"
)

const envelopeVersion = 1

// requestEnvelope is the request contract from stage 2.
type requestEnvelope struct {
	V          int             `json:"v"`
	Method     string          `json:"method"`
	HostID     string          `json:"hostId"`
	OpID       string          `json:"opId"`
	TimeoutSec int             `json:"timeoutSec"`
	Args       json.RawMessage `json:"args"`
}

// responseMeta is the meta block of a successful response.
type responseMeta struct {
	HostApiVersion string `json:"hostApiVersion,omitempty"`
	DurationMs     int64  `json:"durationMs"`
}

// successEnvelope is the success contract from stage 2.
type successEnvelope struct {
	V        int            `json:"v"`
	OK       bool           `json:"ok"`
	Data     any            `json:"data"`
	Warnings []string       `json:"warnings"`
	Meta     responseMeta   `json:"meta"`
}

// rawArgs returns the args JSON or an empty object.
func rawArgs(raw json.RawMessage) []byte {
	trimmed := strings.TrimSpace(string(raw))
	if trimmed == "" || trimmed == "null" {
		return []byte("{}")
	}
	return []byte(trimmed)
}
