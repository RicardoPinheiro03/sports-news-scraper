package store

import (
	"strings"
	"unicode"

	"golang.org/x/text/unicode/norm"
)

// normalizeTitle makes titles comparable: no accents, small letters, and one space for
// everything between two words.
func normalizeTitle(title string) string {
	var b strings.Builder
	gap := false
	for _, r := range norm.NFD.String(title) {
		switch {
		case unicode.IsMark(r):
		case unicode.IsLetter(r) || unicode.IsDigit(r):
			if gap && b.Len() > 0 {
				b.WriteByte(' ')
			}
			gap = false
			b.WriteRune(unicode.ToLower(r))
		default:
			gap = true
		}
	}
	return b.String()
}
