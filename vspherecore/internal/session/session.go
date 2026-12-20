// Package session keeps the registry of host sessions: connect/disconnect,
// status, one session per host, per-host serialization and a single relogin
// attempt on NotAuthenticated.
package session

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/vmware/govmomi/find"
	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/property"
	vmsession "github.com/vmware/govmomi/session"
	"github.com/vmware/govmomi/session/keepalive"
	"github.com/vmware/govmomi/vim25"
	"github.com/vmware/govmomi/vim25/mo"
	"github.com/vmware/govmomi/vim25/soap"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/logbuf"
	"app.vpod.core/internal/transport"
)

const (
	// keepAliveInterval keeps the SOAP session alive while the process is
	// running, so idle periods do not expire it and trigger a new Login event.
	keepAliveInterval = 10 * time.Minute
	// maxStoredSessionAge limits how long a persisted session cookie is tried
	// after the previous process has exited.
	maxStoredSessionAge = 24 * time.Hour
)

// ConnectRequest is the input of session.connect.
type ConnectRequest struct {
	HostID   string
	URL      string
	User     string
	Password string
	TLSMode  string
	Pin      string
	Locale   string
}

// Permission is one permission entry returned by session.connect.
type Permission struct {
	Principal string `json:"principal"`
	Group     bool   `json:"group"`
	RoleID    int32  `json:"roleId"`
	RoleName  string `json:"roleName"`
	Propagate bool   `json:"propagate"`
}

// ConnectResult is the data of session.connect.
type ConnectResult struct {
	HostApiVersion string       `json:"hostApiVersion"`
	ProductVersion string       `json:"productVersion"`
	Build          string       `json:"build"`
	Role           string       `json:"role"`
	Permissions    []Permission `json:"permissions"`
}

// StatusResult is the data of session.status.
type StatusResult struct {
	Connected  bool   `json:"connected"`
	ApiVersion string `json:"apiVersion"`
	LastError  string `json:"lastError"`
}

// Session is one connected ESXi host.
type Session struct {
	HostID string

	BaseURL  *url.URL
	Endpoint *url.URL

	User     string
	Locale   string
	TLSMode  string
	Pin      string
	pass     string
	password string // kept for SSH auth; never serialized or logged

	Soap   *soap.Client
	Vim    *vim25.Client
	SM     *vmsession.Manager
	Finder *find.Finder
	PC     *property.Collector

	HostRef  types.ManagedObjectReference
	HostName string

	ApiVersion     string
	ProductVersion string
	Build          string
	Role           string
	Permissions    []Permission

	sem       chan struct{}
	reloginMu sync.Mutex
	storeDir  string
	KeepAlive *keepalive.HandlerSOAP

	mu        sync.Mutex
	connected bool
	lastError string
	sshPin    string
}

// Password returns the password for SSH authentication.
func (s *Session) Password() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.password
}

// SSHPin returns the TOFU-pinned SSH host key fingerprint (hex).
func (s *Session) SSHPin() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.sshPin
}

// SetSSHPin stores the SSH host key fingerprint and persists it so the
// TOFU pin survives a session restore in a new process.
func (s *Session) SetSSHPin(pin string) {
	s.mu.Lock()
	changed := s.sshPin != pin
	s.sshPin = pin
	s.mu.Unlock()
	if changed {
		s.persistSession()
	}
}

// Status reports whether the session is considered connected and the last
// error code.
func (s *Session) Status() (bool, string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.connected, s.lastError
}

// SetStatus sets the connected flag and last error.
func (s *Session) SetStatus(connected bool, lastError string) {
	s.mu.Lock()
	s.connected = connected
	s.lastError = lastError
	s.mu.Unlock()
}

// SetLastError records the last error code.
func (s *Session) SetLastError(code string) {
	s.mu.Lock()
	s.lastError = code
	s.mu.Unlock()
}

// ClearLastError clears the last error after a successful call.
func (s *Session) ClearLastError() {
	s.mu.Lock()
	s.lastError = ""
	s.mu.Unlock()
}

// HostRefOrErr returns the host MoRef or PROPERTY_NOT_FOUND.
func (s *Session) HostRefOrErr() (types.ManagedObjectReference, error) {
	if s.HostRef.Value == "" {
		return types.ManagedObjectReference{}, errs.New(errs.CodePropertyNotFound, "HostSystem not found on the host", "the host did not report HostSystem; check the connection", false, nil)
	}
	return s.HostRef, nil
}

func (s *Session) sameTarget(base *url.URL, user string, profile transport.Profile, pin string) bool {
	if s.BaseURL == nil || s.BaseURL.Host != base.Host ||
		s.User != user || s.TLSMode != string(profile) {
		return false
	}
	// An omitted pin in a repeated session.connect reuses the already verified
	// session instead of forcing Logout + Login. A different non-empty pin
	// still means a changed trust decision and requires a new connection.
	return pin == "" || s.Pin == pin
}

func (s *Session) connectResult() *ConnectResult {
	perms := make([]Permission, len(s.Permissions))
	copy(perms, s.Permissions)
	return &ConnectResult{
		HostApiVersion: s.ApiVersion,
		ProductVersion: s.ProductVersion,
		Build:          s.Build,
		Role:           s.Role,
		Permissions:    perms,
	}
}

// Manager is the registry of sessions.
type Manager struct {
	mu       sync.Mutex
	sessions map[string]*Session
	storeDir string
}

// NewManager creates an empty registry.
func NewManager() *Manager {
	return &Manager{sessions: map[string]*Session{}}
}

// SetStoreDir configures the directory used to persist SOAP session cookies
// across process restarts. An empty value disables persistence.
func (m *Manager) SetStoreDir(dir string) {
	m.mu.Lock()
	m.storeDir = strings.TrimSpace(dir)
	m.mu.Unlock()
}

var defaultManager = NewManager()

// Default returns the process-wide session registry.
func Default() *Manager { return defaultManager }

// Connect establishes a session to the host. Credentials are never logged;
// a wrong password fails with AUTH_FAILED and is never retried.
func (m *Manager) Connect(ctx context.Context, req ConnectRequest) (*ConnectResult, error) {
	start := time.Now()
	base, err := transport.NormalizeBaseURL(req.URL)
	if err != nil {
		return nil, err
	}
	endpoint, err := transport.EndpointURL(req.URL)
	if err != nil {
		return nil, err
	}
	hostID := strings.TrimSpace(req.HostID)
	if hostID == "" {
		hostID = base.Hostname()
	}
	profile, err := transport.ParseProfile(req.TLSMode)
	if err != nil {
		return nil, err
	}
	pin := ""
	if strings.TrimSpace(req.Pin) != "" {
		pin, err = transport.NormalizePin(req.Pin)
		if err != nil {
			return nil, err
		}
	}
	user := strings.TrimSpace(req.User)
	if user == "" {
		return nil, errs.New(errs.CodeAuthFailed, "user name is empty", "enter the ESXi user name", false, nil)
	}
	if req.Password == "" {
		return nil, errs.New(errs.CodeAuthFailed, "password is empty", "enter the ESXi user password", false, nil)
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	if existing := m.sessions[hostID]; existing != nil {
		if ok, _ := existing.Status(); ok && existing.sameTarget(base, user, profile, pin) {
			return existing.connectResult(), nil
		}
		m.disconnectLocked(ctx, hostID)
	}

	sc, vimClient, sm, ka, err := newClient(ctx, endpoint, profile, pin)
	if err != nil {
		return nil, err
	}

	// Try to reuse the SOAP session persisted by a previous process before
	// issuing a new Login (which would add a "logged in" event on the host).
	restored := false
	var rec *storedSession
	if r, ok := loadStoredSession(m.storeDir, hostID); ok && r.matches(endpoint, user, profile, pin) {
		if setStoredCookies(sc, endpoint, r) && validateStoredSession(ctx, sm, user) {
			restored = true
			rec = r
			ka.Start()
		}
	}
	if !restored {
		if err := sm.Login(ctx, url.UserPassword(user, req.Password)); err != nil {
			mapped := errs.FromError(err)
			// Одна попытка Login = одна запись; повторов при AUTH_FAILED нет.
			logbuf.Default().Warn("session.connect: Login rejected host=%s code=%s", hostID, mapped.Code)
			return nil, mapped
		}
	}
	logbuf.Default().AddSecret(req.Password)

	about := vimClient.ServiceContent.About
	s := &Session{
		HostID:         hostID,
		BaseURL:        base,
		Endpoint:       endpoint,
		User:           user,
		pass:           req.Password,
		password:       req.Password,
		Locale:         req.Locale,
		TLSMode:        string(profile),
		Pin:            pin,
		Soap:           sc,
		Vim:            vimClient,
		SM:             sm,
		PC:             property.DefaultCollector(vimClient),
		ApiVersion:     about.ApiVersion,
		ProductVersion: about.Version,
		Build:          about.Build,
		Permissions:    []Permission{},
		sem:            make(chan struct{}, 1),
		storeDir:       m.storeDir,
		KeepAlive:      ka,
		connected:      true,
	}
	if rec != nil && rec.SSHPin != "" {
		s.sshPin = rec.SSHPin
	}
	if req.Locale != "" {
		if lerr := sm.SetLocale(ctx, req.Locale); lerr != nil {
			logbuf.Default().Warn("session.connect: SetLocale(%s) failed: %s", req.Locale, errs.CodeOf(lerr))
		}
	}

	finder := find.NewFinder(vimClient, true)
	// Для standalone ESXi Finder требует явно заданный Datacenter (ha-datacenter).
	if dc, derr := finder.DefaultDatacenter(ctx); derr == nil && dc != nil {
		finder.SetDatacenter(dc)
	}
	s.Finder = finder
	hosts, herr := finder.HostSystemList(ctx, "*")
	if herr == nil && len(hosts) > 0 {
		s.HostRef = hosts[0].Reference()
		var hs mo.HostSystem
		if nerr := s.PC.RetrieveOne(ctx, s.HostRef, []string{"name"}, &hs); nerr == nil {
			s.HostName = hs.Name
		}
	} else if herr != nil {
		logbuf.Default().Warn("session.connect: HostSystemList: %s", errs.CodeOf(herr))
	}
	s.Role, s.Permissions = readPermissions(ctx, s)

	m.sessions[hostID] = s
	if restored {
		// Refresh the stored record (cookies may have been rotated).
		s.persistSession()
		logbuf.Default().Info("session.connect: restored host=%s url=%s user=%s tls=%s api=%s build=%s role=%s durationMs=%d",
			hostID, base.Host, user, profile, s.ApiVersion, s.Build, s.Role, time.Since(start).Milliseconds())
	} else {
		s.persistSession()
		logbuf.Default().Info("session.connect: host=%s url=%s user=%s tls=%s api=%s build=%s role=%s durationMs=%d",
			hostID, base.Host, user, profile, s.ApiVersion, s.Build, s.Role, time.Since(start).Milliseconds())
	}
	return s.connectResult(), nil
}

// newClient builds a SOAP client with the TLS profile, wraps it with a
// keepalive handler and returns the session manager.
func newClient(ctx context.Context, endpoint *url.URL, profile transport.Profile, pin string) (*soap.Client, *vim25.Client, *vmsession.Manager, *keepalive.HandlerSOAP, error) {
	tlsCfg, err := transport.NewTLSConfig(profile, pin, false)
	if err != nil {
		return nil, nil, nil, nil, err
	}
	sc := soap.NewClient(endpoint, false)
	tr := sc.DefaultTransport()
	tr.TLSClientConfig = tlsCfg
	// Локальные хосты ESXi не должны ходить через системный прокси.
	tr.Proxy = nil

	vimClient, err := vim25.NewClient(ctx, sc)
	if err != nil {
		return nil, nil, nil, nil, errs.FromError(err)
	}
	ka := keepalive.NewHandlerSOAP(vimClient.RoundTripper, keepAliveInterval, nil)
	vimClient.RoundTripper = ka
	sm := vmsession.NewManager(vimClient)
	return sc, vimClient, sm, ka, nil
}

// storedCookie is a serialized SOAP session cookie.
type storedCookie struct {
	Name   string `json:"name"`
	Value  string `json:"value"`
	Path   string `json:"path,omitempty"`
	Domain string `json:"domain,omitempty"`
	Secure bool   `json:"secure,omitempty"`
}

// storedSession is the persisted part of a session: cookies and non-secret
// connection metadata. The password is never stored here.
type storedSession struct {
	Endpoint string         `json:"endpoint"`
	User     string         `json:"user"`
	TLSMode  string         `json:"tlsMode"`
	Pin      string         `json:"pin"`
	Cookies  []storedCookie `json:"cookies"`
	SSHPin   string         `json:"sshPin,omitempty"`
	SavedAt  int64          `json:"savedAt"`
}

func (r *storedSession) matches(endpoint *url.URL, user string, profile transport.Profile, pin string) bool {
	return r != nil && endpoint != nil && r.Endpoint == endpoint.String() &&
		r.User == user && r.TLSMode == string(profile) && r.Pin == pin &&
		len(r.Cookies) > 0
}

func sessionFilePath(dir, hostID string) string {
	sum := sha256.Sum256([]byte(hostID))
	return filepath.Join(dir, hex.EncodeToString(sum[:])+".json")
}

func loadStoredSession(dir, hostID string) (*storedSession, bool) {
	if strings.TrimSpace(dir) == "" || hostID == "" {
		return nil, false
	}
	b, err := os.ReadFile(sessionFilePath(dir, hostID))
	if err != nil {
		return nil, false
	}
	var rec storedSession
	if err := json.Unmarshal(b, &rec); err != nil {
		return nil, false
	}
	if rec.SavedAt > 0 && time.Since(time.UnixMilli(rec.SavedAt)) > maxStoredSessionAge {
		return nil, false
	}
	return &rec, true
}

func saveStoredSession(dir, hostID string, rec *storedSession) error {
	if strings.TrimSpace(dir) == "" || hostID == "" || rec == nil {
		return nil
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	b, err := json.Marshal(rec)
	if err != nil {
		return err
	}
	path := sessionFilePath(dir, hostID)
	tmp, err := os.CreateTemp(dir, ".session-*")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	if _, err := tmp.Write(b); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpName)
		return err
	}
	if err := tmp.Close(); err != nil {
		_ = os.Remove(tmpName)
		return err
	}
	_ = os.Chmod(tmpName, 0o600)
	if err := os.Rename(tmpName, path); err != nil {
		_ = os.Remove(tmpName)
		return err
	}
	return nil
}

func deleteStoredSession(dir, hostID string) {
	if strings.TrimSpace(dir) == "" || hostID == "" {
		return
	}
	_ = os.Remove(sessionFilePath(dir, hostID))
}

func setStoredCookies(sc *soap.Client, endpoint *url.URL, rec *storedSession) bool {
	if sc == nil || sc.Jar == nil || endpoint == nil || rec == nil {
		return false
	}
	cookies := make([]*http.Cookie, 0, len(rec.Cookies))
	for _, c := range rec.Cookies {
		if c.Name == "" || c.Value == "" {
			continue
		}
		cookies = append(cookies, &http.Cookie{
			Name:   c.Name,
			Value:  c.Value,
			Path:   c.Path,
			Domain: c.Domain,
			Secure: c.Secure,
		})
	}
	if len(cookies) == 0 {
		return false
	}
	sc.Jar.SetCookies(endpoint, cookies)
	return true
}

func cookiesFor(sc *soap.Client, endpoint *url.URL) []storedCookie {
	if sc == nil || sc.Jar == nil || endpoint == nil {
		return nil
	}
	cookies := sc.Jar.Cookies(endpoint)
	out := make([]storedCookie, 0, len(cookies))
	for _, c := range cookies {
		if c.Name == "" || c.Value == "" {
			continue
		}
		out = append(out, storedCookie{
			Name:   c.Name,
			Value:  c.Value,
			Path:   c.Path,
			Domain: c.Domain,
			Secure: c.Secure,
		})
	}
	return out
}

// validateStoredSession checks that the restored cookie still maps to an
// active session of the same user. An expired cookie returns false and the
// caller falls back to Login.
func validateStoredSession(ctx context.Context, sm *vmsession.Manager, user string) bool {
	if sm == nil {
		return false
	}
	us, err := sm.UserSession(ctx)
	if err != nil || us == nil {
		return false
	}
	if us.UserName != "" && !strings.EqualFold(us.UserName, user) {
		prefix := strings.ToLower(user) + "@"
		if !strings.HasPrefix(strings.ToLower(us.UserName), prefix) {
			return false
		}
	}
	return true
}

// persistSession saves the SOAP cookie (and SSH TOFU pin) for this host so a
// new process can reuse the session without a new Login.
func (s *Session) persistSession() {
	if s == nil || strings.TrimSpace(s.storeDir) == "" || s.Soap == nil || s.Endpoint == nil {
		return
	}
	rec := &storedSession{
		Endpoint: s.Endpoint.String(),
		User:     s.User,
		TLSMode:  s.TLSMode,
		Pin:      s.Pin,
		Cookies:  cookiesFor(s.Soap, s.Endpoint),
		SSHPin:   s.SSHPin(),
		SavedAt:  time.Now().UnixMilli(),
	}
	if len(rec.Cookies) == 0 {
		return
	}
	if err := saveStoredSession(s.storeDir, s.HostID, rec); err != nil {
		logbuf.Default().Warn("session: could not persist session host=%s: %s", s.HostID, errs.SanitizeText(err.Error()))
	}
}

func (s *Session) clearPersisted() {
	if s == nil || strings.TrimSpace(s.storeDir) == "" {
		return
	}
	deleteStoredSession(s.storeDir, s.HostID)
}

// readPermissions reads the role list and entity permissions of the host.
// Failures are not fatal: the role stays empty.
func readPermissions(ctx context.Context, s *Session) (string, []Permission) {
	perms := []Permission{}
	if s.Vim == nil || s.Vim.ServiceContent.AuthorizationManager == nil {
		return "", perms
	}
	am := object.NewAuthorizationManager(s.Vim)
	roles, err := am.RoleList(ctx)
	if err != nil {
		logbuf.Default().Warn("session.connect: RoleList: %s", errs.CodeOf(err))
		return "", perms
	}
	byID := map[int32]string{}
	for _, r := range roles {
		byID[r.RoleId] = r.Name
	}
	roleName := ""
	if s.HostRef.Value != "" {
		list, perr := am.RetrieveEntityPermissions(ctx, s.HostRef, true)
		if perr != nil {
			logbuf.Default().Warn("session.connect: RetrieveEntityPermissions: %s", errs.CodeOf(perr))
		} else {
			for _, p := range list {
				name := byID[p.RoleId]
				perms = append(perms, Permission{
					Principal: p.Principal,
					Group:     p.Group,
					RoleID:    p.RoleId,
					RoleName:  name,
					Propagate: p.Propagate,
				})
				if roleName == "" && !p.Group && strings.EqualFold(p.Principal, s.User) {
					roleName = name
				}
			}
		}
	}
	return roleName, perms
}

func (m *Manager) disconnectLocked(ctx context.Context, hostID string) {
	s := m.sessions[hostID]
	if s == nil {
		deleteStoredSession(m.storeDir, hostID)
		return
	}
	delete(m.sessions, hostID)
	lctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := s.SM.Logout(lctx); err != nil {
		logbuf.Default().Warn("session.disconnect: Logout host=%s: %s", hostID, errs.CodeOf(err))
	}
	if s.KeepAlive != nil {
		s.KeepAlive.Stop()
	}
	s.clearPersisted()
	s.mu.Lock()
	oldPass := s.password
	s.connected = false
	s.pass = ""
	s.password = ""
	s.mu.Unlock()
	logbuf.Default().RemoveSecret(oldPass)
	logbuf.Default().Info("session.disconnect: host=%s", hostID)
}

// Disconnect closes the session for hostID. It is idempotent.
func (m *Manager) Disconnect(ctx context.Context, hostID string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.disconnectLocked(ctx, hostID)
	return nil
}

// Status returns the session state for hostID.
func (m *Manager) Status(hostID string) StatusResult {
	m.mu.Lock()
	s := m.sessions[hostID]
	m.mu.Unlock()
	if s == nil {
		return StatusResult{Connected: false, ApiVersion: "", LastError: ""}
	}
	ok, last := s.Status()
	return StatusResult{Connected: ok, ApiVersion: s.ApiVersion, LastError: last}
}

// ApiVersion returns the host API version for hostID or "".
func (m *Manager) ApiVersion(hostID string) string {
	m.mu.Lock()
	s := m.sessions[hostID]
	m.mu.Unlock()
	if s == nil {
		return ""
	}
	return s.ApiVersion
}

// Get returns an active session or SESSION_EXPIRED.
func (m *Manager) Get(hostID string) (*Session, error) {
	m.mu.Lock()
	s := m.sessions[hostID]
	m.mu.Unlock()
	if s == nil {
		return nil, errs.New(errs.CodeSessionExpired, "host session is not established", "run session.connect", false, nil)
	}
	if ok, _ := s.Status(); !ok {
		return nil, errs.New(errs.CodeSessionExpired, "host session is not active", "run session.connect", false, nil)
	}
	return s, nil
}

// Call runs fn against the host session. Calls to one host are serialized.
// On NotAuthenticated it performs exactly one relogin and retries fn once.
func (m *Manager) Call(ctx context.Context, hostID string, fn func(s *Session) error) error {
	s, err := m.Get(hostID)
	if err != nil {
		return err
	}
	select {
	case s.sem <- struct{}{}:
		defer func() { <-s.sem }()
	case <-ctx.Done():
		return errs.FromError(ctx.Err())
	}
	err = fn(s)
	if err != nil && isNotAuthenticated(err) {
		logbuf.Default().Warn("session: NotAuthenticated host=%s, performing a single relogin", hostID)
		if rerr := s.relogin(ctx); rerr != nil {
			return rerr
		}
		err = fn(s)
		if err != nil && isNotAuthenticated(err) {
			s.SetStatus(false, string(errs.CodeSessionExpired))
			s.clearPersisted()
			return errs.New(errs.CodeSessionExpired, "session expired and was not restored after relogin", "run session.connect again", false, nil)
		}
	}
	if err != nil {
		mapped := errs.FromError(err)
		s.SetLastError(string(mapped.Code))
		return mapped
	}
	s.ClearLastError()
	return nil
}

// relogin performs one Login attempt with the stored credentials.
func (s *Session) relogin(ctx context.Context) error {
	s.reloginMu.Lock()
	defer s.reloginMu.Unlock()
	pass := s.Password()
	if pass == "" {
		s.SetStatus(false, string(errs.CodeSessionExpired))
		s.clearPersisted()
		return errs.New(errs.CodeSessionExpired, "session is closed, password is unavailable", "run session.connect", false, nil)
	}
	if err := s.SM.Login(ctx, url.UserPassword(s.User, pass)); err != nil {
		mapped := errs.FromError(err)
		// AUTH_FAILED не повторяем: помечаем сессию неактивной.
		s.SetStatus(false, string(mapped.Code))
		s.clearPersisted()
		return mapped
	}
	s.SetStatus(true, "")
	// Persist the new session cookie so a restarted process reuses it.
	s.persistSession()
	logbuf.Default().Info("session: relogin completed host=%s", s.HostID)
	return nil
}

func isNotAuthenticated(err error) bool {
	if err == nil {
		return false
	}
	if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
		return false
	}
	if _, ok := errs.FaultOf(err).(*types.NotAuthenticated); ok {
		return true
	}
	return strings.Contains(strings.ToLower(err.Error()), "notauthenticated")
}

// Describe returns a short human-readable session label for logs.
func (s *Session) Describe() string {
	return fmt.Sprintf("%s (%s)", s.HostID, s.BaseURL.Host)
}
