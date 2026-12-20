// Package errs defines the closed list of error codes and maps transport,
// TLS and vSphere faults to them. Every error crosses the gomobile boundary
// as a JSON envelope string.
package errs

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/url"
	"reflect"
	"regexp"
	"strings"
	"syscall"

	"github.com/vmware/govmomi/vim25/soap"
	"github.com/vmware/govmomi/vim25/types"
)

// Code is one of the closed error codes from the contract.
type Code string

const (
	CodeNetworkUnreachable Code = "NETWORK_UNREACHABLE"
	CodeTLSUntrusted       Code = "TLS_UNTRUSTED"
	CodeTLSHandshake       Code = "TLS_HANDSHAKE"
	CodeTLSPinMismatch     Code = "TLS_PIN_MISMATCH"
	CodeAuthFailed         Code = "AUTH_FAILED"
	CodeAuthLocked         Code = "AUTH_LOCKED"
	CodeSessionExpired     Code = "SESSION_EXPIRED"
	CodeNoPermission       Code = "NO_PERMISSION"
	CodeLicenseRestricted  Code = "LICENSE_RESTRICTED"
	CodeUnsupportedVersion Code = "UNSUPPORTED_VERSION"
	CodePropertyNotFound   Code = "PROPERTY_NOT_FOUND"
	CodeTimeout            Code = "TIMEOUT"
	CodeCancelled          Code = "CANCELLED"
	CodeSSHDisabled        Code = "SSH_DISABLED"
	CodeSSHAuthFailed      Code = "SSH_AUTH_FAILED"
	CodeSSHHostKeyMismatch Code = "SSH_HOSTKEY_MISMATCH"
	CodeCommandFailed      Code = "COMMAND_FAILED"
	CodeTaskFailed         Code = "TASK_FAILED"
	CodeNotImplemented     Code = "NOT_IMPLEMENTED"
	CodeInternal           Code = "INTERNAL"
)

// Error is the error payload of the envelope.
type Error struct {
	Code      Code           `json:"code"`
	Message   string         `json:"message"`
	Hint      string         `json:"hint"`
	Retryable bool           `json:"retryable"`
	Details   map[string]any `json:"details"`
}

// errorEnvelope mirrors the error envelope from the contract.
type errorEnvelope struct {
	V     int    `json:"v"`
	OK    bool   `json:"ok"`
	Error *Error `json:"error"`
}

// codedError is implemented by transport/ssh errors that carry their own
// code, hint and details without importing this package's types.
type codedError interface {
	error
	ErrorCode() Code
	ErrorHint() string
	Retryable() bool
	ErrorDetails() map[string]any
}

var secretRe = regexp.MustCompile(`(?i)(password|passwd|pwd|secret|token|cookie|vmware_soap_session|authorization)("?\s*[=:]\s*)("[^"]*"|[^\s,;}&]+)`)

// SanitizeText removes secret-looking key/value pairs from a message.
func SanitizeText(s string) string {
	return secretRe.ReplaceAllString(s, "${1}${2}***")
}

// New builds an error with normalized details.
func New(code Code, message, hint string, retryable bool, details map[string]any) *Error {
	if details == nil {
		details = map[string]any{}
	}
	return &Error{
		Code:      code,
		Message:   SanitizeText(message),
		Hint:      hint,
		Retryable: retryable,
		Details:   details,
	}
}

// Error returns the JSON error envelope expected by the Kotlin side.
func (e *Error) Error() string {
	if e.Details == nil {
		e.Details = map[string]any{}
	}
	b, err := json.Marshal(errorEnvelope{V: 1, OK: false, Error: e})
	if err != nil {
		return `{"v":1,"ok":false,"error":{"code":"INTERNAL","message":"failed to marshal error","hint":"","retryable":false,"details":{}}}`
	}
	return string(b)
}

// CodeOf returns the contract code for any error.
func CodeOf(err error) Code {
	if err == nil {
		return ""
	}
	var e *Error
	if errors.As(err, &e) {
		return e.Code
	}
	return FromError(err).Code
}

// Is reports whether err maps to the given code.
func Is(err error, code Code) bool {
	return CodeOf(err) == code
}

// FromError maps any error to a contract error. It never returns nil for a
// non-nil error.
func FromError(err error) *Error {
	if err == nil {
		return nil
	}
	var e *Error
	if errors.As(err, &e) {
		return e
	}
	if errors.Is(err, context.Canceled) {
		return New(CodeCancelled, "operation cancelled", "the call was cancelled via Cancel(opId) or the context expired", false, nil)
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return New(CodeTimeout, "operation timed out", "increase timeoutSec or retry the call", true, nil)
	}
	var ce codedError
	if errors.As(err, &ce) {
		return New(ce.ErrorCode(), err.Error(), ce.ErrorHint(), ce.Retryable(), ce.ErrorDetails())
	}

	msg := SanitizeText(err.Error())
	low := strings.ToLower(msg)

	// TLS and certificate problems.
	if isCertError(err) || strings.Contains(low, "certificate signed by unknown authority") ||
		strings.Contains(low, "x509:") || strings.Contains(low, "certificate is valid for") ||
		strings.Contains(low, "certificate has expired") {
		return New(CodeTLSUntrusted, msg, "host certificate is not trusted: check the fingerprint with tls.probe and connect in tofu mode with a pin", false, nil)
	}
	if errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) {
		return New(CodeNetworkUnreachable, msg, "connection closed by the host; check ESXi availability", true, nil)
	}
	var recErr tls.RecordHeaderError
	if errors.As(err, &recErr) || strings.Contains(low, "tls:") || strings.Contains(low, "remote error: tls") {
		hint := "check the TLS profile; for legacy ESXi (5.x) enable legacy mode with a pin"
		return New(CodeTLSHandshake, msg, hint, false, nil)
	}

	// Network problems.
	if errors.Is(err, syscall.ECONNREFUSED) || errors.Is(err, syscall.EHOSTUNREACH) ||
		errors.Is(err, syscall.ENETUNREACH) || errors.Is(err, syscall.ECONNRESET) ||
		strings.Contains(low, "connection refused") || strings.Contains(low, "actively refused") ||
		strings.Contains(low, "no connection could be made") || strings.Contains(low, "no route to host") ||
		strings.Contains(low, "connection reset") || strings.Contains(low, "network is unreachable") ||
		strings.Contains(low, "host is down") || strings.Contains(low, "connectex") {
		return New(CodeNetworkUnreachable, msg, "host is unreachable over the network: check the address, port 443 and ESXi availability", true, nil)
	}
	var dnsErr *net.DNSError
	if errors.As(err, &dnsErr) {
		return New(CodeNetworkUnreachable, msg, "could not resolve the host name; check the address", true, nil)
	}
	var ne net.Error
	if errors.As(err, &ne) && ne.Timeout() {
		return New(CodeTimeout, msg, "host did not respond in time; check ESXi availability and increase timeoutSec", true, nil)
	}
	if strings.Contains(low, "i/o timeout") || strings.Contains(low, "context deadline exceeded") {
		return New(CodeTimeout, msg, "host did not respond in time; increase timeoutSec", true, nil)
	}
	var ue *url.Error
	if errors.As(err, &ue) && ue.Err != nil {
		if mapped := FromError(ue.Err); mapped.Code != CodeInternal {
			return mapped
		}
	}

	// vSphere faults.
	if fault := FaultOf(err); fault != nil {
		if mapped := mapFault(fault, msg, low); mapped != nil {
			return mapped
		}
	}

	return New(CodeInternal, msg, "internal core error; see logs.drain for details", false, nil)
}

func isCertError(err error) bool {
	var ua x509.UnknownAuthorityError
	if errors.As(err, &ua) {
		return true
	}
	var he x509.HostnameError
	if errors.As(err, &he) {
		return true
	}
	var ci x509.CertificateInvalidError
	if errors.As(err, &ci) {
		return true
	}
	return false
}

// FaultOf extracts a vSphere fault from a govmomi error, including wrapped
// url.Error values and SOAP faults decoded as value types (govmomi v0.56.2
// decodes e.g. InvalidLogin as types.InvalidLogin, not *types.InvalidLogin).
func FaultOf(err error) types.BaseMethodFault {
	if err == nil {
		return nil
	}
	var ue *url.Error
	if errors.As(err, &ue) && ue.Err != nil {
		if f := FaultOf(ue.Err); f != nil {
			return f
		}
	}
	if soap.IsVimFault(err) {
		if f := soap.ToVimFault(err); f != nil {
			return f
		}
	}
	if soap.IsSoapFault(err) {
		if sf := soap.ToSoapFault(err); sf != nil && sf.Detail.Fault != nil {
			return toBaseFault(sf.Detail.Fault)
		}
	}
	return nil
}

// toBaseFault converts a SOAP fault value to types.BaseMethodFault. If the
// value is not a pointer (as produced by the XML decoder), a pointer copy is
// created because govmomi fault methods are defined on pointers.
func toBaseFault(x types.AnyType) types.BaseMethodFault {
	if x == nil {
		return nil
	}
	if bf, ok := x.(types.BaseMethodFault); ok {
		return bf
	}
	rv := reflect.ValueOf(x)
	if rv.Kind() == reflect.Ptr {
		return nil
	}
	pv := reflect.New(rv.Type())
	pv.Elem().Set(rv)
	if bf, ok := pv.Interface().(types.BaseMethodFault); ok {
		return bf
	}
	return nil
}

func mapFault(fault types.BaseMethodFault, msg, low string) *Error {
	switch fault.(type) {
	case *types.InvalidLogin:
		if strings.Contains(low, "lock") {
			return New(CodeAuthLocked, msg, "account is locked after failed attempts; wait or unlock it via DCUI", false, nil)
		}
		return New(CodeAuthFailed, msg, "wrong user name or password; automatic retries are disabled", false, nil)
	case *types.NotAuthenticated:
		return New(CodeSessionExpired, msg, "session expired; run session.connect", true, nil)
	case *types.NoPermission:
		return New(CodeNoPermission, msg, "insufficient permissions for the operation", false, nil)
	case *types.LicenseRestricted:
		return New(CodeLicenseRestricted, msg, "operation is restricted by the host license", false, nil)
	case *types.UnsupportedVimApiVersion:
		return New(CodeUnsupportedVersion, msg, "host API version is not supported", false, nil)
	case *types.InvalidProperty:
		return New(CodePropertyNotFound, msg, "property is not available on this host version", false, nil)
	case *types.NotImplemented, *types.MethodNotFound:
		return New(CodeNotImplemented, msg, "method is not implemented on this host", false, nil)
	case *types.InvalidArgument, *types.InvalidRequest, *types.SystemError, *types.InvalidState, *types.InvalidLocale:
		return New(CodeInternal, msg, "host rejected the request; check the parameters", false, nil)
	case *types.TaskInProgress:
		return New(CodeInternal, msg, "task is already in progress; retry later", true, nil)
	case *types.HostConnectFault:
		return New(CodeNetworkUnreachable, msg, "host is unavailable", true, nil)
	case *types.RequestCanceled:
		return New(CodeCancelled, msg, "operation cancelled by the host", false, nil)
	case *types.Timedout:
		return New(CodeTimeout, msg, "host did not respond in time", true, nil)
	}
	return nil
}
