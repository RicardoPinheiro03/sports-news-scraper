package app

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"testing"
	"time"
)

// matches checks a value against a schema of contracts/storage. It knows only the words that
// those schemas use, and it refuses a field that the schema does not have.
func matches(t *testing.T, file string, value any) error {
	t.Helper()
	return matchSchema(file, readSchema(t, file), readAllSchemas(t), value)
}

func readAllSchemas(t *testing.T) map[string]map[string]any {
	t.Helper()
	all := map[string]map[string]any{}
	for _, file := range []string{"clean-text.schema.json", "redis-article.schema.json"} {
		all[file] = readSchema(t, file)
	}
	return all
}

func readSchema(t *testing.T, file string) map[string]any {
	t.Helper()
	data, err := os.ReadFile(filepath.Join("..", "..", "..", "contracts", "storage", file))
	if err != nil {
		t.Fatal(err)
	}
	var schema map[string]any
	if err := json.Unmarshal(data, &schema); err != nil {
		t.Fatal(err)
	}
	return schema
}

func matchSchema(file string, schema map[string]any, all map[string]map[string]any, value any) error {
	if ref, ok := schema["$ref"].(string); ok {
		target, path, _ := strings.Cut(ref, "#/")
		if target == "" {
			target = file
		}
		next := all[target]
		for name := range strings.SplitSeq(path, "/") {
			next, _ = next[name].(map[string]any)
		}
		if next == nil {
			return fmt.Errorf("unknown reference %s", ref)
		}
		return matchSchema(target, next, all, value)
	}
	if options, ok := schema["oneOf"].([]any); ok {
		n := 0
		for _, option := range options {
			if matchSchema(file, option.(map[string]any), all, value) == nil {
				n++
			}
		}
		if n != 1 {
			return fmt.Errorf("%d options match, not 1", n)
		}
	}
	if want, ok := schema["const"]; ok && !reflect.DeepEqual(value, want) {
		return fmt.Errorf("not the value %v", want)
	}
	if list, ok := schema["enum"].([]any); ok && !slices.Contains(list, value) {
		return fmt.Errorf("not one of %v", list)
	}
	if !hasType(schema["type"], value) {
		return fmt.Errorf("not of the type %v", schema["type"])
	}
	if text, ok := value.(string); ok && schema["format"] == "date-time" {
		if _, err := time.Parse(time.RFC3339, text); err != nil {
			return err
		}
	}
	if list, ok := value.([]any); ok && schema["items"] != nil {
		for i, item := range list {
			if err := matchSchema(file, schema["items"].(map[string]any), all, item); err != nil {
				return fmt.Errorf("%d: %w", i, err)
			}
		}
	}
	object, isObject := value.(map[string]any)
	properties, _ := schema["properties"].(map[string]any)
	if !isObject || properties == nil {
		return nil
	}
	for _, name := range schema["required"].([]any) {
		if _, ok := object[name.(string)]; !ok {
			return fmt.Errorf("%s is missing", name)
		}
	}
	for name, field := range object {
		property, ok := properties[name].(map[string]any)
		if !ok {
			return fmt.Errorf("%s is not in the schema", name)
		}
		if err := matchSchema(file, property, all, field); err != nil {
			return fmt.Errorf("%s: %w", name, err)
		}
	}
	return nil
}

func hasType(want, value any) bool {
	switch want := want.(type) {
	case nil:
		return true
	case []any:
		return slices.ContainsFunc(want, func(w any) bool { return hasType(w, value) })
	}
	switch v := value.(type) {
	case nil:
		return want == "null"
	case string:
		return want == "string"
	case bool:
		return want == "boolean"
	case float64:
		return want == "integer" && v == float64(int64(v))
	case []any:
		return want == "array"
	case map[string]any:
		return want == "object"
	}
	return false
}

// The check itself must find problems, or the other tests prove nothing.
func TestSchemaCheckFindsProblems(t *testing.T) {
	for body, good := range map[string]bool{
		`{"version":1,"blocks":[]}`: true,
		`{"version":1,"blocks":[{"type":"quote","text":"a"},{"type":"list","ordered":true,"items":["a"]}]}`: true,
		`{"version":2,"blocks":[]}`:                                 false,
		`{"version":1}`:                                             false,
		`{"version":1,"blocks":null}`:                               false,
		`{"version":1,"blocks":[],"more":1}`:                        false,
		`{"version":1,"blocks":[{"type":"html","text":"a"}]}`:       false,
		`{"version":1,"blocks":[{"type":"list","items":["a"]}]}`:    false,
		`{"version":1,"blocks":[{"type":"paragraph","text":null}]}`: false,
	} {
		var value any
		if err := json.Unmarshal([]byte(body), &value); err != nil {
			t.Fatal(err)
		}
		if err := matches(t, "clean-text.schema.json", value); (err == nil) != good {
			t.Errorf("%s: got %v", body, err)
		}
	}
}
