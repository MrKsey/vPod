package transport

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"errors"
	"math/big"
	"net"
	"strings"
	"testing"
	"time"

	"app.vpod.core/internal/errs"
)

func selfSignedCert(t *testing.T) (tls.Certificate, *x509.Certificate) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate key: %v", err)
	}
	tmpl := &x509.Certificate{
		SerialNumber: big.NewInt(1),
		Subject:      pkix.Name{CommonName: "vpod-test"},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		IPAddresses:  []net.IP{net.ParseIP("127.0.0.1")},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create cert: %v", err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatalf("parse cert: %v", err)
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, cert
}

func TestNormalizePinAndFormat(t *testing.T) {
	hexPin := strings.Repeat("ab", 32)
	colon := FormatColon(hexPin)
	if !strings.Contains(colon, ":") || len(colon) != 95 {
		t.Fatalf("unexpected colon format: %q", colon)
	}
	got, err := NormalizePin(colon)
	if err != nil {
		t.Fatalf("NormalizePin: %v", err)
	}
	if got != hexPin {
		t.Fatalf("normalize: got %s want %s", got, hexPin)
	}
	if _, err := NormalizePin("zz"); err == nil {
		t.Fatalf("expected error for short pin")
	}
	if IsValidPin("not-a-pin") {
		t.Fatalf("IsValidPin must be false")
	}
	if IsValidPin(colon) == false {
		t.Fatalf("IsValidPin must be true for colon format")
	}
}

func TestNewTLSConfigProfiles(t *testing.T) {
	pin := strings.Repeat("cd", 32)
	if _, err := NewTLSConfig(TOFU, "", false); err == nil || errs.CodeOf(err) != errs.CodeTLSUntrusted {
		t.Fatalf("tofu without pin: %v", err)
	}
	if _, err := NewTLSConfig(Legacy, "", false); err == nil {
		t.Fatalf("legacy without pin must fail")
	}
	cfg, err := NewTLSConfig(Strict, "", false)
	if err != nil {
		t.Fatalf("strict: %v", err)
	}
	if cfg.InsecureSkipVerify || cfg.VerifyPeerCertificate != nil {
		t.Fatalf("strict without pin must verify the chain")
	}
	cfg, err = NewTLSConfig(TOFU, pin, false)
	if err != nil {
		t.Fatalf("tofu: %v", err)
	}
	if !cfg.InsecureSkipVerify || cfg.VerifyPeerCertificate == nil {
		t.Fatalf("tofu must use pin verification")
	}
	cfg, err = NewTLSConfig(Legacy, pin, false)
	if err != nil {
		t.Fatalf("legacy: %v", err)
	}
	if cfg.MinVersion != tls.VersionTLS10 || len(cfg.CipherSuites) == 0 {
		t.Fatalf("legacy must allow TLS 1.0 and legacy ciphers")
	}
	if _, err := NewTLSConfig(Strict, pin, true); err != nil {
		t.Fatalf("strict+legacy with pin: %v", err)
	}
	if _, err := NewTLSConfig(TOFU, "", true); err == nil {
		t.Fatalf("legacy flag without pin must fail")
	}
}

func TestPinVerifierMismatch(t *testing.T) {
	cert, x509Cert := selfSignedCert(t)
	want := strings.Repeat("00", 32)
	verify := PinVerifier(want)
	err := verify([][]byte{x509Cert.Raw}, nil)
	if err == nil {
		t.Fatalf("expected mismatch")
	}
	var pm *PinMismatchError
	if !errors.As(err, &pm) {
		t.Fatalf("expected PinMismatchError, got %T", err)
	}
	mapped := errs.FromError(err)
	if mapped.Code != errs.CodeTLSPinMismatch {
		t.Fatalf("code: %s", mapped.Code)
	}
	if mapped.Details["expected"] != FormatColon(want) {
		t.Fatalf("details.expected: %v", mapped.Details["expected"])
	}
	if mapped.Details["got"] != FormatColon(Sha256Hex(x509Cert.Raw)) {
		t.Fatalf("details.got: %v", mapped.Details["got"])
	}
	if err := verify([][]byte{x509Cert.Raw}, nil); err == nil {
		t.Fatalf("unexpected nil")
	}
	good := PinVerifier(Sha256Hex(cert.Certificate[0]))
	if err := good([][]byte{cert.Certificate[0]}, nil); err != nil {
		t.Fatalf("good pin rejected: %v", err)
	}
}

func TestProbe(t *testing.T) {
	cert, x509Cert := selfSignedCert(t)
	ln, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				_ = conn.(*tls.Conn).Handshake()
				_ = conn.Close()
			}(c)
		}
	}()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	res, err := Probe(ctx, "https://"+ln.Addr().String()+"/", false)
	if err != nil {
		t.Fatalf("Probe: %v", err)
	}
	if res.SHA256 != Sha256Hex(x509Cert.Raw) {
		t.Fatalf("sha256: %s", res.SHA256)
	}
	if res.Protocol != "TLS 1.2" && res.Protocol != "TLS 1.3" {
		t.Fatalf("protocol: %s", res.Protocol)
	}
	if res.Cipher == "" || res.Subject == "" || res.NotAfter == "" {
		t.Fatalf("incomplete probe result: %+v", res)
	}
}

func TestURLHelpers(t *testing.T) {
	u, err := NormalizeBaseURL("192.0.2.10")
	if err != nil {
		t.Fatalf("NormalizeBaseURL: %v", err)
	}
	if u.Scheme != "https" || u.Host != "192.0.2.10:443" {
		t.Fatalf("unexpected url: %s", u.String())
	}
	ep, err := EndpointURL("https://192.0.2.10/")
	if err != nil {
		t.Fatalf("EndpointURL: %v", err)
	}
	if ep.String() != "https://192.0.2.10:443/sdk" {
		t.Fatalf("endpoint: %s", ep.String())
	}
	// Адрес можно вводить с http:// или https://, с портом и слешем или без них:
	// все варианты нормализуются к https://host:port.
	for _, raw := range []string{
		"http://192.0.2.10",
		"https://192.0.2.10",
		"http://192.0.2.10/",
		"https://192.0.2.10/",
	} {
		got, err := NormalizeBaseURL(raw)
		if err != nil {
			t.Fatalf("NormalizeBaseURL(%q): %v", raw, err)
		}
		if got.Scheme != "https" || got.Host != "192.0.2.10:443" {
			t.Fatalf("NormalizeBaseURL(%q) = %s", raw, got.String())
		}
	}
	for _, raw := range []string{
		"http://192.0.2.10:8443",
		"https://192.0.2.10:8443",
		"http://192.0.2.10:8443/",
		"https://192.0.2.10:8443/",
	} {
		got, err := NormalizeBaseURL(raw)
		if err != nil {
			t.Fatalf("NormalizeBaseURL(%q): %v", raw, err)
		}
		if got.Scheme != "https" || got.Host != "192.0.2.10:8443" {
			t.Fatalf("NormalizeBaseURL(%q) = %s", raw, got.String())
		}
	}
	if _, err := NormalizeBaseURL("ftp://192.0.2.10/"); err == nil {
		t.Fatalf("ftp must be rejected")
	}
	host, port, err := HostPort("https://host.local:8443/")
	if err != nil || host != "host.local" || port != "8443" {
		t.Fatalf("HostPort: %s %s %v", host, port, err)
	}
}
