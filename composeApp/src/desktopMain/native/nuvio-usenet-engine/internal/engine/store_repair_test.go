package engine

import (
	"bytes"
	"context"
	"errors"
	"io"
	"testing"

	"github.com/javi11/nntppool/v4"
)

// damagingBody serves a corrupted copy of payload for the first `damaged`
// calls (CRC mismatch, like a bad transfer or one provider's bad copy) and a
// good copy after that. It records the context of each call.
type damagingBody struct {
	payload []byte
	damaged int
	calls   int
	ctxs    []context.Context
	missing bool
}

func (c *damagingBody) BodyStream(ctx context.Context, id string, w io.Writer, meta ...func(nntppool.YEncMeta)) (*nntppool.ArticleBody, error) {
	return c.BodyStreamPriority(ctx, id, w, meta...)
}

func (c *damagingBody) BodyStreamPriority(ctx context.Context, id string, w io.Writer, meta ...func(nntppool.YEncMeta)) (*nntppool.ArticleBody, error) {
	c.calls++
	c.ctxs = append(c.ctxs, ctx)
	if c.missing {
		return nil, nntppool.ErrArticleNotFound
	}
	meta[0](nntppool.YEncMeta{FileSize: int64(len(c.payload)), FileName: "fixture.mkv"})
	provider := "news1"
	if c.calls > 1 {
		provider = "news2"
	}
	if c.calls <= c.damaged {
		bad := append([]byte(nil), c.payload...)
		bad[len(bad)/2] ^= 0xff
		w.Write(bad)
		return &nntppool.ArticleBody{Encoding: nntppool.EncodingYEnc, ExpectedCRC: 1, CRC: 2, Provider: provider}, nntppool.ErrCRCMismatch
	}
	w.Write(c.payload)
	return &nntppool.ArticleBody{Encoding: nntppool.EncodingYEnc, ExpectedCRC: 1, CRC: 1, CRCValid: true, Provider: provider}, nil
}

func readWholeArticle(t *testing.T, store *Store, size int) ([]byte, error) {
	t.Helper()
	a := store.acquire("repair@test", false)
	if a == nil {
		t.Fatal("acquire returned nil")
	}
	defer store.release(a)
	got := make([]byte, size)
	n, err := a.readAt(context.Background(), got, 0)
	return got[:n], err
}

func TestDamagedArticleIsRefetchedFromAnotherProvider(t *testing.T) {
	client := &damagingBody{payload: payload(4096), damaged: 1}
	store := NewStore(context.Background(), client, 1<<20)
	defer store.Close()
	got, err := readWholeArticle(t, store, 4096)
	if err != nil || !bytes.Equal(got, client.payload) {
		t.Fatalf("repaired read: n=%d err=%v", len(got), err)
	}
	if client.calls != 2 {
		t.Fatalf("calls = %d, want 2 (one damaged, one repair)", client.calls)
	}
	if avoided := nntppool.AvoidedProvider(client.ctxs[1]); avoided != "news1" {
		t.Fatalf("repair avoided %q, want the provider that sent the damaged body", avoided)
	}
	if store.stats.Repairs != 1 || store.stats.RepairsFailed != 0 {
		t.Fatalf("stats = %+v", store.stats)
	}
}

func TestArticleDamagedTwiceFailsAsInvalid(t *testing.T) {
	client := &damagingBody{payload: payload(4096), damaged: 2}
	store := NewStore(context.Background(), client, 1<<20)
	defer store.Close()
	_, err := readWholeArticle(t, store, 4096)
	if permanentStreamFailure(err) != "invalid-article" {
		t.Fatalf("err = %v, want invalid-article", err)
	}
	if client.calls != 2 {
		t.Fatalf("calls = %d, want 2 (no more than one repair)", client.calls)
	}
	if store.stats.Repairs != 1 || store.stats.RepairsFailed != 1 {
		t.Fatalf("stats = %+v", store.stats)
	}
}

func TestMissingArticleIsNotRepaired(t *testing.T) {
	client := &damagingBody{payload: payload(4096), missing: true}
	store := NewStore(context.Background(), client, 1<<20)
	defer store.Close()
	_, err := readWholeArticle(t, store, 4096)
	if !errors.Is(err, nntppool.ErrArticleNotFound) {
		t.Fatalf("err = %v, want a missing article", err)
	}
	if client.calls != 1 || store.stats.Repairs != 0 {
		t.Fatalf("calls = %d, stats = %+v: a miss is the pool's to fall back on, not a repair", client.calls, store.stats)
	}
}

func TestStreamFailureKeepsItsDetail(t *testing.T) {
	var f streamFailure
	f.record(io.EOF) // not a stream failure
	f.record(errors.Join(errInvalidArticle, errors.New("article CRC mismatch")))
	if f.get() != "invalid-article" || f.getDetail() == "" {
		t.Fatalf("kind=%q detail=%q", f.get(), f.getDetail())
	}
}
