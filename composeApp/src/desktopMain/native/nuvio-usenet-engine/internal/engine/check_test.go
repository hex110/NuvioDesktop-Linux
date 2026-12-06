package engine

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"github.com/NuvioMedia/nuvio-usenet-engine/internal/testsupport/nntpserver"
)

// A check reads a release as far as an open does and answers as an open would, but leaves no
// session behind, and several run at once.
func TestCheckAnswersAsAnOpenWithoutASession(t *testing.T) {
	xml, articles := fixture([]inputFile{{name: "Release.2026.1080p.mkv", data: mkvPayload(300000)}})
	provider, err := nntpserver.New(nntpserver.Config{Articles: articles})
	if err != nil {
		t.Fatal(err)
	}
	defer provider.Close()
	// A server whose articles were removed: the same release fails there.
	emptied, err := nntpserver.New(nntpserver.Config{Articles: map[string][]byte{}})
	if err != nil {
		t.Fatal(err)
	}
	defer emptied.Close()
	nzb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, xml) }))
	defer nzb.Close()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	app := NewServer(ctx, "secret", nil, nzb.Client())
	defer app.Close()
	srv := httptest.NewServer(app)
	defer srv.Close()
	check := func(path string) (int, string) {
		server := provider.Addr()
		if path == "/gone" {
			server = emptied.Addr()
		}
		b, _ := json.Marshal(OpenRequest{NZBURL: nzb.URL + path, Servers: []string{"nntp://" + server + "/4"},
			Config: Config{AllowPrivateNetwork: true}})
		r, _ := http.NewRequest(http.MethodPost, srv.URL+"/check", bytes.NewReader(b))
		r.Header.Set("Authorization", "Bearer secret")
		resp, err := srv.Client().Do(r)
		if err != nil {
			t.Error(err)
			return 0, ""
		}
		defer resp.Body.Close()
		io.Copy(io.Discard, resp.Body)
		return resp.StatusCode, resp.Header.Get("X-Usenet-Failure")
	}
	var wg sync.WaitGroup
	results := make([][2]any, 4)
	for i, path := range []string{"/good", "/gone", "/good", "/gone"} {
		wg.Add(1)
		go func() {
			defer wg.Done()
			status, failure := check(path)
			results[i] = [2]any{status, failure}
		}()
	}
	wg.Wait()
	for i, want := range [][2]any{{200, ""}, {422, "missing-article"}, {200, ""}, {422, "missing-article"}} {
		if results[i] != want {
			t.Errorf("check %d = %v, want %v", i, results[i], want)
		}
	}
	app.mu.Lock()
	sessions := len(app.sessions)
	app.mu.Unlock()
	if sessions != 0 {
		t.Fatalf("checks left %d sessions", sessions)
	}
}
