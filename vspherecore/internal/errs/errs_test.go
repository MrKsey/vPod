package errs

import (
	"context"
	"crypto/x509"
	"encoding/json"
	"errors"
	"net"
	"strings"
	"syscall"
	"testing"

	"github.com/vmware/govmomi/vim25/soap"
	"github.com/vmware/govmomi/vim25/types"
)

func TestErrorEnvelope(t *testing.T) {
	e := New(CodeAuthFailed, "неверный пароль", "проверьте пароль", false, nil)
	var env struct {
		V     int  `json:"v"`
		OK    bool `json:"ok"`
		Error struct {
			Code      string         `json:"code"`
			Message   string         `json:"message"`
			Hint      string         `json:"hint"`
			Retryable bool           `json:"retryable"`
			Details   map[string]any `json:"details"`
		} `json:"error"`
	}
	if err := json.Unmarshal([]byte(e.Error()), &env); err != nil {
		t.Fatalf("error is not JSON: %v (%s)", err, e.Error())
	}
	if env.V != 1 || env.OK || env.Error.Code != "AUTH_FAILED" || env.Error.Details == nil {
		t.Fatalf("unexpected envelope: %+v", env)
	}
	if env.Error.Message != "неверный пароль" || env.Error.Retryable {
		t.Fatalf("unexpected fields: %+v", env.Error)
	}
}

func TestFromErrorBasic(t *testing.T) {
	if CodeOf(context.Canceled) != CodeCancelled {
		t.Fatalf("canceled: %s", CodeOf(context.Canceled))
	}
	if CodeOf(context.DeadlineExceeded) != CodeTimeout {
		t.Fatalf("deadline: %s", CodeOf(context.DeadlineExceeded))
	}
	if CodeOf(errors.New("boom")) != CodeInternal {
		t.Fatalf("plain error must be INTERNAL")
	}
	if CodeOf(&x509.UnknownAuthorityError{}) != CodeTLSUntrusted {
		t.Fatalf("x509: %s", CodeOf(&x509.UnknownAuthorityError{}))
	}
	opErr := &net.OpError{Op: "dial", Net: "tcp", Err: syscall.ECONNREFUSED}
	if CodeOf(opErr) != CodeNetworkUnreachable {
		t.Fatalf("econnrefused: %s", CodeOf(opErr))
	}
	if !FromError(opErr).Retryable {
		t.Fatalf("network errors must be retryable")
	}
	// Windows: connectex формулирует отказ иначе, чем POSIX.
	winErr := errors.New(`Post "https://127.0.0.1:1/sdk": dial tcp 127.0.0.1:1: connectex: No connection could be made because the target machine actively refused it.`)
	if CodeOf(winErr) != CodeNetworkUnreachable {
		t.Fatalf("windows refused: %s", CodeOf(winErr))
	}
}

func TestFromErrorSoapFaults(t *testing.T) {
	mk := func(f types.BaseMethodFault) error {
		return soap.WrapVimFault(f)
	}
	cases := []struct {
		fault types.BaseMethodFault
		want  Code
	}{
		{&types.InvalidLogin{}, CodeAuthFailed},
		{&types.NotAuthenticated{}, CodeSessionExpired},
		{&types.NoPermission{}, CodeNoPermission},
		{&types.LicenseRestricted{}, CodeLicenseRestricted},
		{&types.InvalidProperty{}, CodePropertyNotFound},
		{&types.NotImplemented{}, CodeNotImplemented},
		{&types.MethodNotFound{}, CodeNotImplemented},
		{&types.HostConnectFault{}, CodeNetworkUnreachable},
		{&types.RequestCanceled{}, CodeCancelled},
		{&types.Timedout{}, CodeTimeout},
		{&types.SystemError{}, CodeInternal},
	}
	for _, tc := range cases {
		got := CodeOf(mk(tc.fault))
		if got != tc.want {
			t.Fatalf("%T: got %s want %s", tc.fault, got, tc.want)
		}
	}
}

type fakeCoded struct{}

func (fakeCoded) Error() string                { return "fake" }
func (fakeCoded) ErrorCode() Code              { return CodeSSHHostKeyMismatch }
func (fakeCoded) ErrorHint() string            { return "hint" }
func (fakeCoded) Retryable() bool              { return false }
func (fakeCoded) ErrorDetails() map[string]any { return map[string]any{"a": 1} }

func TestToBaseFaultValueTypes(t *testing.T) {
	// govmomi v0.56.2 декодирует SOAP fault как значение, а не указатель.
	bf := toBaseFault(types.InvalidLogin{})
	if _, ok := bf.(*types.InvalidLogin); !ok {
		t.Fatalf("expected *types.InvalidLogin, got %T", bf)
	}
	bf = toBaseFault(types.NotAuthenticated{})
	if _, ok := bf.(*types.NotAuthenticated); !ok {
		t.Fatalf("expected *types.NotAuthenticated, got %T", bf)
	}
	if toBaseFault(nil) != nil {
		t.Fatalf("nil must stay nil")
	}
	if toBaseFault("text") != nil {
		t.Fatalf("non-fault must return nil")
	}
}

func TestCodedError(t *testing.T) {
	e := FromError(fakeCoded{})
	if e.Code != CodeSSHHostKeyMismatch || e.Hint != "hint" || e.Details["a"] != 1 {
		t.Fatalf("unexpected: %+v", e)
	}
}

func TestSanitizeText(t *testing.T) {
	in := `password=SuperSecret1 cookie: abc123 "password":"TopSecret2" ok=true`
	out := SanitizeText(in)
	for _, secret := range []string{"SuperSecret1", "abc123", "TopSecret2"} {
		if strings.Contains(out, secret) {
			t.Fatalf("secret %q leaked: %s", secret, out)
		}
	}
	if !strings.Contains(out, "ok=true") {
		t.Fatalf("non-secret data lost: %s", out)
	}
}
