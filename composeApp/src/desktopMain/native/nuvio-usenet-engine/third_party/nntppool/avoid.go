package nntppool

import "context"

type avoidedProviderKey struct{}

// WithAvoidedProvider returns a context whose requests try the named provider
// (ArticleBody.Provider) after the other main providers instead of first. A
// body that failed its CRC or yEnc checks on one provider is usually intact on
// another; the avoided provider is still asked if no other one answers.
func WithAvoidedProvider(ctx context.Context, provider string) context.Context {
	if provider == "" {
		return ctx
	}
	return context.WithValue(ctx, avoidedProviderKey{}, provider)
}

// AvoidedProvider returns the provider WithAvoidedProvider named on ctx, or "".
func AvoidedProvider(ctx context.Context) string {
	if ctx == nil {
		return ""
	}
	name, _ := ctx.Value(avoidedProviderKey{}).(string)
	return name
}
