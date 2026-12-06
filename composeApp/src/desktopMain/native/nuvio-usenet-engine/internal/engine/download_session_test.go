package engine

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/NuvioMedia/nuvio-usenet-engine/internal/testsupport/nntpserver"
)

// A download session the app names in keepSessionIds survives every playback open, and does not
// count against the two playback sessions a replacement needs.
func TestRetainedDownloadSurvivesPlaybackOpens(t *testing.T) {
	want := payload(256 << 10)
	xml, articles := fixture([]inputFile{{"movie.mkv", want, nil}})
	provider, err := nntpserver.New(nntpserver.Config{Articles: articles})
	if err != nil {
		t.Fatal(err)
	}
	defer provider.Close()
	nzb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, xml) }))
	defer nzb.Close()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	app := NewServer(ctx, "secret", nil, nzb.Client())
	defer app.Close()
	srv := httptest.NewServer(app)
	defer srv.Close()
	open := func(keep string, downloads []string) (string, string) {
		t.Helper()
		b, _ := json.Marshal(OpenRequest{KeepSessionID: &keep, KeepSessionIDs: downloads, NZBURL: nzb.URL,
			Servers: []string{"nntp://" + provider.Addr() + "/1"}, Config: Config{AllowPrivateNetwork: true}})
		r, _ := http.NewRequest(http.MethodPost, srv.URL+"/sessions", bytes.NewReader(b))
		r.Header.Set("Authorization", "Bearer secret")
		resp, err := srv.Client().Do(r)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		if resp.StatusCode != 200 {
			b, _ := io.ReadAll(resp.Body)
			t.Fatalf("open: %d %s", resp.StatusCode, b)
		}
		var result struct{ ID, Path string }
		if err := json.NewDecoder(resp.Body).Decode(&result); err != nil {
			t.Fatal(err)
		}
		return result.ID, result.Path
	}
	read := func(path string) {
		t.Helper()
		resp, err := srv.Client().Get(srv.URL + path)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		got, err := io.ReadAll(resp.Body)
		if err != nil || !bytes.Equal(got, want) {
			t.Fatalf("read: status=%d len=%d err=%v", resp.StatusCode, len(got), err)
		}
	}
	download, downloadPath := open("", []string{"previous-download"})
	kept := []string{download}
	first, _ := open("", kept)
	second, secondPath := open(first, kept)
	app.mu.Lock()
	_, alive := app.sessions[download]
	count := len(app.sessions)
	app.mu.Unlock()
	if !alive || count != 3 {
		t.Fatalf("download dropped by playback opens: alive=%v sessions=%d", alive, count)
	}
	read(downloadPath)
	read(secondPath)
	// An open that no longer names the download abandons it like any other session.
	open(second, nil)
	app.mu.Lock()
	_, alive = app.sessions[download]
	app.mu.Unlock()
	if alive {
		t.Fatal("unnamed download session retained")
	}
}
