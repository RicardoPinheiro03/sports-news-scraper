import js from '@eslint/js';
import reactHooks from 'eslint-plugin-react-hooks';
import tseslint from 'typescript-eslint';

// Everything that puts a text into the page as HTML.
const HTML_NAMES = '/^(dangerouslySetInnerHTML|innerHTML|outerHTML|insertAdjacentHTML|srcDoc)$/i';
const WRITE = '[property.name=/^write(ln)?$/]';

export default tseslint.config(
  { ignores: ['dist', 'dist-demo', 'test-results', 'playwright-report'] },
  js.configs.recommended,
  tseslint.configs.strict,
  reactHooks.configs.flat.recommended,
  {
    // SECURITY.md: scraped text is always shown as text, never as HTML.
    files: ['src/**/*.{ts,tsx}'],
    rules: {
      'no-restricted-syntax': [
        'error',
        ...[
          'JSXAttribute[name.name=/^(dangerouslySetInnerHTML|srcDoc)$/i]',
          // Also as a key, for example in props that are spread.
          `Property[key.name=${HTML_NAMES}]`,
          `Property[key.value=${HTML_NAMES}]`,
          `MemberExpression[property.name=${HTML_NAMES}]`,
          `MemberExpression[property.value=${HTML_NAMES}]`,
          `MemberExpression[object.name='document']${WRITE}`,
          `MemberExpression[object.property.name='document']${WRITE}`,
        ].map((selector) => ({
          selector,
          message: 'Never insert HTML. Show scraped text as text.',
        })),
      ],
    },
  },
);
