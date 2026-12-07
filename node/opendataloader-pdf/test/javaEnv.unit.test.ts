import { describe, it, expect } from 'vitest';
import { _javaEnv } from '../src/index';

describe('_javaEnv', () => {
  it.each([
    [{}, true],
    [{ LANG: 'C' }, true],
    [{ LC_ALL: 'POSIX', LANG: 'en_US.UTF-8' }, true],
    [{ LANG: 'en_US.UTF-8' }, false],
    [{ LC_CTYPE: 'vi_VN.utf8' }, false],
    [{ LC_ALL: 'C.UTF-8' }, false],
  ])('on linux with %o overrides=%s', (env, expectOverride) => {
    const result = _javaEnv(env as Record<string, string | undefined>, 'linux');
    if (expectOverride) {
      expect(result?.LC_ALL).toBe('C.UTF-8');
    } else {
      expect(result).toBeUndefined();
    }
  });

  it.each(['darwin', 'win32'] as string[])('leaves %s untouched', (platform) => {
    expect(_javaEnv({}, platform)).toBeUndefined();
  });
});
