// Package transport implements TLS profiles (strict, tofu, legacy),
// certificate pinning and the tls.probe operation.
package transport

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"fmt"
	"net"
	"net/url"
	"strings"
	"time"

	"app.vpod.core/internal/errs"
)

// Profile is a TLS trust profile.
type Profile string

const (
	Strict Profile = "strict"
	TOFU   Profile = "tofu"
	Legacy Profile = "legacy"
)

// PinMismatchError is returned when the peer certificate does not match the
// pinned SHA-256 fingerprint.
type PinMismatchError struct {
	Want string // normalized hex (lowercase, no separators)
	Got  string
}

func (e *PinMismatchError) Error() string {
	return fmt.Sprintf("certificate fingerprint mismatch: expected %s, got %s", FormatColon(e.Want), FormatColon(e.Got))
}

// ErrorCode implements the codedError contract.
func (e *PinMismatchError) ErrorCode() errs.Code { return errs.CodeTLSPinMismatch }

// ErrorHint implements the codedError contract.
func (e *PinMismatchError) ErrorHint() string {
	return "host certificate changed or the pin is wrong; verify the fingerprint with tls.probe"
}

// Retryable implements the codedError contract.
func (e *PinMismatchError) Retryable() bool { return false }

// ErrorDetails implements the codedError contract.
func (e *PinMismatchError) ErrorDetails() map[string]any {
	return map[string]any{"expected": FormatColon(e.Want), "got": FormatColon(e.Got)}
}

// ProbeResult is the data of tls.probe.
type ProbeResult struct {
	SHA256   string `json:"sha256"`
	Subject  string `json:"subject"`
	Issuer   string `json:"issuer"`
	NotAfter string `json:"notAfter"`
	Protocol string `json:"protocol"`
	Cipher   string `json:"cipher"`
}

// ParseProfile parses a TLS mode string. Empty means strict.
func ParseProfile(s string) (Profile, error) {
	switch strings.ToLower(strings.TrimSpace(s)) {
	case "", "strict":
		return Strict, nil
	case "tofu":
		return TOFU, nil
	case "legacy":
		return Legacy, nil
	}
	return "", errs.New(errs.CodeInternal, "unknown TLS profile: "+s, "allowed: strict, tofu, legacy", false, nil)
}

// NormalizeBaseURL validates the URL and ensures the https scheme.
// Plain "host", "host:port", "http://..." and "https://..." (with or without
// a trailing slash) are all accepted: ESXi serves the vSphere API over HTTPS
// only, so an http:// prefix is treated as https://.
func NormalizeBaseURL(raw string) (*url.URL, error) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return nil, errs.New(errs.CodeInternal, "host URL is empty", "specify an address like https://host/", false, nil)
	}
	if !strings.Contains(s, "://") {
		s = "https://" + s
	}
	u, err := url.Parse(s)
	if err != nil {
		return nil, errs.New(errs.CodeNetworkUnreachable, "invalid URL: "+err.Error(), "specify an address like https://host/", false, nil)
	}
	if strings.EqualFold(u.Scheme, "http") {
		u.Scheme = "https"
	}
	if !strings.EqualFold(u.Scheme, "https") {
		return nil, errs.New(errs.CodeNetworkUnreachable, "only https is supported", "specify an address like https://host/", false, nil)
	}
	if u.Hostname() == "" {
		return nil, errs.New(errs.CodeNetworkUnreachable, "URL has no host", "specify an address like https://host/", false, nil)
	}
	if u.Port() == "" {
		u.Host = net.JoinHostPort(u.Hostname(), "443")
	}
	return u, nil
}

// EndpointURL builds the https://host:port/sdk endpoint URL.
func EndpointURL(raw string) (*url.URL, error) {
	base, err := NormalizeBaseURL(raw)
	if err != nil {
		return nil, err
	}
	u := *base
	u.Path = "/sdk"
	u.RawQuery = ""
	u.Fragment = ""
	return &u, nil
}

// HostPort extracts the host and port from a URL.
func HostPort(raw string) (host, port string, err error) {
	base, err := NormalizeBaseURL(raw)
	if err != nil {
		return "", "", err
	}
	return base.Hostname(), base.Port(), nil
}

// NormalizePin validates and normalizes a SHA-256 fingerprint.
func NormalizePin(s string) (string, error) {
	v := strings.ToLower(strings.TrimSpace(s))
	v = strings.NewReplacer(":", "", "-", "", " ", "", "\t", "").Replace(v)
	if len(v) != 64 {
		return "", errs.New(errs.CodeTLSUntrusted, "invalid SHA-256 fingerprint", "expected 64 hex characters (colons are allowed)", false, nil)
	}
	if _, err := hex.DecodeString(v); err != nil {
		return "", errs.New(errs.CodeTLSUntrusted, "invalid SHA-256 fingerprint", "the fingerprint must contain hex characters only", false, nil)
	}
	return v, nil
}

// IsValidPin reports whether s is a valid SHA-256 fingerprint.
func IsValidPin(s string) bool {
	_, err := NormalizePin(s)
	return err == nil
}

// FormatColon formats a normalized hex fingerprint as AA:BB:...
func FormatColon(hexPin string) string {
	v := strings.ToLower(strings.TrimSpace(hexPin))
	v = strings.NewReplacer(":", "", "-", "", " ", "").Replace(v)
	if len(v) == 0 {
		return ""
	}
	parts := make([]string, 0, len(v)/2)
	for i := 0; i+2 <= len(v); i += 2 {
		parts = append(parts, strings.ToUpper(v[i:i+2]))
	}
	return strings.Join(parts, ":")
}

// Sha256Hex returns the lowercase hex SHA-256 of data.
func Sha256Hex(data []byte) string {
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])
}

// PinVerifier returns a VerifyPeerCertificate callback that checks the leaf
// certificate against the pinned fingerprint.
func PinVerifier(want string) func(rawCerts [][]byte, verifiedChains [][]*x509.Certificate) error {
	return func(rawCerts [][]byte, _ [][]*x509.Certificate) error {
		if len(rawCerts) == 0 {
			return &PinMismatchError{Want: want, Got: ""}
		}
		got := Sha256Hex(rawCerts[0])
		if got != want {
			return &PinMismatchError{Want: want, Got: got}
		}
		return nil
	}
}

func legacyCipherSuites() []uint16 {
	return []uint16{
		tls.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
		tls.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
		tls.TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA,
		tls.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,
		tls.TLS_RSA_WITH_AES_256_GCM_SHA384,
		tls.TLS_RSA_WITH_AES_128_GCM_SHA256,
		tls.TLS_RSA_WITH_AES_256_CBC_SHA,
		tls.TLS_RSA_WITH_AES_128_CBC_SHA,
		tls.TLS_RSA_WITH_3DES_EDE_CBC_SHA,
	}
}

// NewTLSConfig builds a TLS config for the given profile.
//   - strict: chain verification; if pin is set, pin verification is used instead.
//   - tofu: pin is required, chain verification is replaced by the pin check.
//   - legacy: pin is required, TLS 1.0 and legacy cipher suites are allowed.
//
// legacyFlag additionally enables legacy TLS for the strict/tofu profiles but
// still requires a pin (there is no "trust all" mode).
func NewTLSConfig(profile Profile, pin string, legacyFlag bool) (*tls.Config, error) {
	cfg := &tls.Config{MinVersion: tls.VersionTLS12}
	needPin := func() (string, error) {
		if strings.TrimSpace(pin) == "" {
			return "", errs.New(errs.CodeTLSUntrusted, "the selected mode requires a SHA-256 pin", "run tls.probe first and confirm the certificate fingerprint", false, nil)
		}
		return NormalizePin(pin)
	}
	switch profile {
	case Strict:
		if strings.TrimSpace(pin) != "" {
			norm, err := NormalizePin(pin)
			if err != nil {
				return nil, err
			}
			cfg.InsecureSkipVerify = true
			cfg.VerifyPeerCertificate = PinVerifier(norm)
		}
	case TOFU:
		norm, err := needPin()
		if err != nil {
			return nil, err
		}
		cfg.InsecureSkipVerify = true
		cfg.VerifyPeerCertificate = PinVerifier(norm)
	case Legacy:
		norm, err := needPin()
		if err != nil {
			return nil, err
		}
		cfg.MinVersion = tls.VersionTLS10
		cfg.CipherSuites = legacyCipherSuites()
		cfg.InsecureSkipVerify = true
		cfg.VerifyPeerCertificate = PinVerifier(norm)
	default:
		return nil, errs.New(errs.CodeInternal, "unknown TLS profile", "allowed: strict, tofu, legacy", false, nil)
	}
	if legacyFlag {
		if _, err := needPin(); err != nil {
			return nil, err
		}
		cfg.MinVersion = tls.VersionTLS10
		cfg.CipherSuites = legacyCipherSuites()
	}
	return cfg, nil
}

func tlsVersionName(v uint16) string {
	switch v {
	case tls.VersionTLS10:
		return "TLS 1.0"
	case tls.VersionTLS11:
		return "TLS 1.1"
	case tls.VersionTLS12:
		return "TLS 1.2"
	case tls.VersionTLS13:
		return "TLS 1.3"
	}
	return fmt.Sprintf("0x%04x", v)
}

// Probe connects to the host over TLS (without any trust decision) and
// returns the certificate fingerprint and negotiated parameters.
func Probe(ctx context.Context, rawURL string, legacy bool) (*ProbeResult, error) {
	host, port, err := HostPort(rawURL)
	if err != nil {
		return nil, err
	}
	addr := net.JoinHostPort(host, port)
	cfg := &tls.Config{InsecureSkipVerify: true, MinVersion: tls.VersionTLS12}
	if legacy {
		cfg.MinVersion = tls.VersionTLS10
		cfg.CipherSuites = legacyCipherSuites()
	}
	d := &tls.Dialer{NetDialer: &net.Dialer{Timeout: 10 * time.Second}, Config: cfg}
	rawConn, err := d.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, errs.FromError(err)
	}
	defer rawConn.Close()
	conn, ok := rawConn.(*tls.Conn)
	if !ok {
		return nil, errs.New(errs.CodeInternal, "unexpected connection type", "", false, nil)
	}
	state := conn.ConnectionState()
	if len(state.PeerCertificates) == 0 {
		return nil, errs.New(errs.CodeTLSHandshake, "server did not present a certificate", "check the host address and port", false, nil)
	}
	cert := state.PeerCertificates[0]
	return &ProbeResult{
		SHA256:   Sha256Hex(cert.Raw),
		Subject:  cert.Subject.String(),
		Issuer:   cert.Issuer.String(),
		NotAfter: cert.NotAfter.UTC().Format(time.RFC3339),
		Protocol: tlsVersionName(state.Version),
		Cipher:   tls.CipherSuiteName(state.CipherSuite),
	}, nil
}
