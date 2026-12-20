package inventory

import (
	"testing"
	"time"

	"app.vpod.core/internal/session"
)

func TestLicenseCacheTTLAndIsolation(t *testing.T) {
	now := time.Now()
	oldNow := cacheNowFn
	cacheNowFn = func() time.Time { return now }
	defer func() {
		cacheNowFn = oldNow
		cacheMu.Lock()
		licenseCache = map[*session.Session]licenseCacheEntry{}
		sshCapsCache = map[*session.Session]sshCapsCacheEntry{}
		cacheMu.Unlock()
	}()

	s := &session.Session{HostID: "cache-test"}
	free := false
	info := &LicenseInfo{Name: "vSphere", IsFree: &free, Keys: []string{"****-0001"}}
	storeLicenseCache(s, info, []string{"warning"})

	got, warnings, ok := cachedLicense(s)
	if !ok || got == nil || got.Name != "vSphere" || got.IsFree == nil || *got.IsFree {
		t.Fatalf("unexpected cached license: %+v ok=%v", got, ok)
	}
	if len(warnings) != 1 || warnings[0] != "warning" {
		t.Fatalf("unexpected cached warnings: %v", warnings)
	}
	// Mutating the returned copy must not affect the cache.
	got.Name = "changed"
	*got.IsFree = true
	got.Keys[0] = "changed"
	got2, _, ok := cachedLicense(s)
	if !ok || got2.Name != "vSphere" || got2.IsFree == nil || *got2.IsFree || got2.Keys[0] != "****-0001" {
		t.Fatalf("cache entry was mutated through returned copy: %+v", got2)
	}

	// After the TTL the entry is stale.
	now = now.Add(licenseCacheTTL + time.Second)
	if _, _, ok := cachedLicense(s); ok {
		t.Fatalf("expired license cache entry must not be returned")
	}

	// SSH caps cache is independent and also expires by TTL.
	storeSSHCapsCache(s, SSHCaps{Enabled: true, Reachable: true}, nil)
	caps, _, ok := cachedSSHCaps(s)
	if !ok || !caps.Enabled || !caps.Reachable {
		t.Fatalf("unexpected cached ssh caps: %+v ok=%v", caps, ok)
	}
	now = now.Add(sshCapsCacheTTL + time.Second)
	if _, _, ok := cachedSSHCaps(s); ok {
		t.Fatalf("expired ssh caps cache entry must not be returned")
	}
}
