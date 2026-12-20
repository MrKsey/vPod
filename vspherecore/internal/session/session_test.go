package session

import (
	"context"
	"crypto/tls"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/vmware/govmomi/simulator"
	"github.com/vmware/govmomi/vim25/soap"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/transport"
)

func TestIsNotAuthenticated(t *testing.T) {
	if !isNotAuthenticated(soap.WrapVimFault(&types.NotAuthenticated{})) {
		t.Fatalf("NotAuthenticated fault must trigger relogin")
	}
	if isNotAuthenticated(soap.WrapVimFault(&types.InvalidLogin{})) {
		t.Fatalf("InvalidLogin must not trigger relogin")
	}
	if isNotAuthenticated(context.Canceled) {
		t.Fatalf("cancel must not trigger relogin")
	}
	if !isNotAuthenticated(errors.New("ServerFaultCode: NotAuthenticated")) {
		t.Fatalf("textual NotAuthenticated must trigger relogin")
	}
	if isNotAuthenticated(nil) {
		t.Fatalf("nil must not trigger relogin")
	}
}

func TestManagerWithoutSession(t *testing.T) {
	m := NewManager()
	if st := m.Status("absent"); st.Connected || st.LastError != "" || st.ApiVersion != "" {
		t.Fatalf("unexpected status: %+v", st)
	}
	if _, err := m.Get("absent"); err == nil {
		t.Fatalf("Get must fail without a session")
	}
	if err := m.Disconnect(context.Background(), "absent"); err != nil {
		t.Fatalf("Disconnect must be idempotent: %v", err)
	}
	if err := m.Call(context.Background(), "absent", func(*Session) error { return nil }); err == nil {
		t.Fatalf("Call must fail without a session")
	}
}

func TestSessionStatusFields(t *testing.T) {
	s := &Session{sem: make(chan struct{}, 1)}
	s.SetStatus(true, "")
	if ok, last := s.Status(); !ok || last != "" {
		t.Fatalf("status: %v %q", ok, last)
	}
	s.SetLastError("TIMEOUT")
	if _, last := s.Status(); last != "TIMEOUT" {
		t.Fatalf("lastError: %q", last)
	}
	s.ClearLastError()
	if _, last := s.Status(); last != "" {
		t.Fatalf("lastError not cleared: %q", last)
	}
	s.SetSSHPin("abc")
	if s.SSHPin() != "abc" {
		t.Fatalf("ssh pin not stored")
	}
}

func TestSameTargetEmptyPinReusesSession(t *testing.T) {
	base, err := transport.NormalizeBaseURL("https://192.0.2.1/")
	if err != nil {
		t.Fatalf("NormalizeBaseURL: %v", err)
	}
	s := &Session{
		BaseURL: base,
		User:    "root",
		TLSMode: string(transport.TOFU),
		Pin:     strings.Repeat("a", 64),
	}
	if !s.sameTarget(base, "root", transport.TOFU, "") {
		t.Fatalf("omitted pin must reuse the existing session")
	}
	if !s.sameTarget(base, "root", transport.TOFU, strings.Repeat("a", 64)) {
		t.Fatalf("matching pin must reuse the existing session")
	}
	if s.sameTarget(base, "root", transport.TOFU, strings.Repeat("b", 64)) {
		t.Fatalf("different pin must not reuse the existing session")
	}
	if s.sameTarget(base, "other", transport.TOFU, "") {
		t.Fatalf("different user must not reuse the existing session")
	}
	if s.sameTarget(base, "root", transport.Legacy, "") {
		t.Fatalf("different TLS profile must not reuse the existing session")
	}
}

func newTestVcsim(t *testing.T) (baseURL, user, pass, pin string) {
	t.Helper()
	model := simulator.VPX()
	model.Datacenter = 1
	model.Host = 1
	model.Cluster = 0
	model.ClusterHost = 0
	model.Machine = 1
	model.Datastore = 1
	model.Autostart = false
	if err := model.Create(); err != nil {
		t.Skipf("vcsim is not available: %v", err)
	}
	t.Cleanup(model.Remove)
	model.Service.TLS = new(tls.Config)
	model.Service.RegisterEndpoints = true
	srv := model.Service.NewServer()
	t.Cleanup(srv.Close)
	pin = transport.Sha256Hex(srv.Certificate().Raw)
	baseURL = "https://" + srv.URL.Host + "/"
	user = "user"
	pass = "pass"
	if srv.URL.User != nil {
		user = srv.URL.User.Username()
		if p, ok := srv.URL.User.Password(); ok {
			pass = p
		}
	}
	return baseURL, user, pass, pin
}

func TestConnectReusesSessionAndPersistsCookie(t *testing.T) {
	baseURL, user, pass, pin := newTestVcsim(t)
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	dir := t.TempDir()
	req := ConnectRequest{
		HostID:   "sim-host",
		URL:      baseURL,
		User:     user,
		Password: pass,
		TLSMode:  "tofu",
		Pin:      pin,
	}

	m1 := NewManager()
	m1.SetStoreDir(dir)
	defer func() { _ = m1.Disconnect(context.Background(), req.HostID) }()
	if _, err := m1.Connect(ctx, req); err != nil {
		t.Fatalf("Connect: %v", err)
	}
	s1, err := m1.Get(req.HostID)
	if err != nil {
		t.Fatalf("Get: %v", err)
	}
	us1, err := s1.SM.UserSession(ctx)
	if err != nil || us1 == nil {
		t.Fatalf("UserSession: %v %v", us1, err)
	}

	// Repeated connect with the same target (including an omitted pin) must
	// reuse the session without a new Login.
	reqNoPin := req
	reqNoPin.Pin = ""
	if _, err := m1.Connect(ctx, reqNoPin); err != nil {
		t.Fatalf("Connect (reuse): %v", err)
	}
	if _, err := m1.Connect(ctx, req); err != nil {
		t.Fatalf("Connect (reuse with pin): %v", err)
	}
	s1After, _ := m1.Get(req.HostID)
	us1After, _ := s1After.SM.UserSession(ctx)
	if us1After == nil || us1After.Key != us1.Key {
		t.Fatalf("repeated Connect created a new session: %q -> %v", us1.Key, us1After)
	}

	// The persisted cookie file must exist and must not contain the password.
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) != 1 {
		t.Fatalf("expected one persisted session file, got %d (%v)", len(entries), err)
	}
	raw, err := os.ReadFile(filepath.Join(dir, entries[0].Name()))
	if err != nil {
		t.Fatalf("read persisted file: %v", err)
	}
	if strings.Contains(string(raw), pass) {
		t.Fatalf("persisted session file must not contain the password")
	}

	// Simulate a new process: a fresh Manager with the same store directory
	// restores the cookie and reuses the existing SOAP session (same key).
	m2 := NewManager()
	m2.SetStoreDir(dir)
	defer func() { _ = m2.Disconnect(context.Background(), req.HostID) }()
	if _, err := m2.Connect(ctx, req); err != nil {
		t.Fatalf("Connect (restore): %v", err)
	}
	s2, err := m2.Get(req.HostID)
	if err != nil {
		t.Fatalf("Get (restore): %v", err)
	}
	us2, err := s2.SM.UserSession(ctx)
	if err != nil || us2 == nil {
		t.Fatalf("UserSession (restore): %v %v", us2, err)
	}
	if us2.Key != us1.Key {
		t.Fatalf("restore performed a new Login: session key %q -> %q", us1.Key, us2.Key)
	}

	// SSH TOFU pin survives the restore as well.
	s2.SetSSHPin(strings.Repeat("c", 64))
	m3 := NewManager()
	m3.SetStoreDir(dir)
	if _, err := m3.Connect(ctx, req); err != nil {
		t.Fatalf("Connect (restore 2): %v", err)
	}
	s3, _ := m3.Get(req.HostID)
	if s3.SSHPin() != strings.Repeat("c", 64) {
		t.Fatalf("SSH pin was not restored: %q", s3.SSHPin())
	}
	_ = m3.Disconnect(context.Background(), req.HostID)

	// Disconnect removes the persisted cookie.
	entries, err = os.ReadDir(dir)
	if err != nil {
		t.Fatalf("read dir after disconnect: %v", err)
	}
	if len(entries) != 0 {
		t.Fatalf("persisted session must be deleted on disconnect, left: %d", len(entries))
	}
}

func TestStoredSessionExpiredCookieFallsBackToLogin(t *testing.T) {
	baseURL, user, pass, pin := newTestVcsim(t)
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	dir := t.TempDir()
	req := ConnectRequest{
		HostID:   "sim-host-expired",
		URL:      baseURL,
		User:     user,
		Password: pass,
		TLSMode:  "tofu",
		Pin:      pin,
	}
	m1 := NewManager()
	m1.SetStoreDir(dir)
	if _, err := m1.Connect(ctx, req); err != nil {
		t.Fatalf("Connect: %v", err)
	}
	s1, _ := m1.Get(req.HostID)
	us1, _ := s1.SM.UserSession(ctx)
	if us1 == nil {
		t.Fatalf("UserSession: nil")
	}
	// Logout invalidates the cookie on the server, then keep the stale file
	// and add a bogus cookie so restore validation fails.
	_ = m1.Disconnect(context.Background(), req.HostID)
	rec := &storedSession{
		Endpoint: "https://" + strings.TrimPrefix(strings.TrimSuffix(baseURL, "/"), "https://") + "/sdk",
		User:     user,
		TLSMode:  "tofu",
		Pin:      pin,
		Cookies:  []storedCookie{{Name: "vmware_soap_session", Value: "expired-session"}},
		SavedAt:  time.Now().UnixMilli(),
	}
	if err := saveStoredSession(dir, req.HostID, rec); err != nil {
		t.Fatalf("saveStoredSession: %v", err)
	}
	m2 := NewManager()
	m2.SetStoreDir(dir)
	defer func() { _ = m2.Disconnect(context.Background(), req.HostID) }()
	if _, err := m2.Connect(ctx, req); err != nil {
		t.Fatalf("Connect with expired cookie: %v", err)
	}
	s2, _ := m2.Get(req.HostID)
	us2, err := s2.SM.UserSession(ctx)
	if err != nil || us2 == nil {
		t.Fatalf("UserSession after fallback login: %v %v", us2, err)
	}
	if us2.Key == us1.Key {
		t.Fatalf("expired cookie must fall back to a new Login")
	}
}
