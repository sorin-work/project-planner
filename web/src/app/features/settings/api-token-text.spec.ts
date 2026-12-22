import { ApiToken } from '../../core/models';
import { isExpired, tokenLine } from './api-token-text';

const now = new Date('2026-03-10T12:00:00Z');
const token = (extra: Partial<ApiToken> = {}): ApiToken => ({
  id: 1, name: 'Script', lastFour: 'ab12', readOnly: true, createdAt: '2026-03-01T12:00:00Z', expiresAt: '2026-04-01T12:00:00Z', ...extra,
});

describe('tokenLine', () => {
  it('says what a token may do, when it was used and when it ends', () => {
    expect(tokenLine(token(), now)).toBe('Read only · never used · expires 1 Apr');
    expect(tokenLine(token({ readOnly: false, lastUsedAt: '2026-03-10T09:00:00Z', expiresAt: '2027-03-01T12:00:00Z' }), now))
      .toBe('Read and write · last used 3 hours ago · expires 1 Mar 2027');
  });

  it('is no more exact about the last hour than the server is', () => {
    expect(tokenLine(token({ lastUsedAt: '2026-03-10T11:20:00Z' }), now)).toContain('used in the last hour');
    expect(tokenLine(token({ lastUsedAt: '2026-03-10T11:00:00Z' }), now)).toContain('last used 1 hour ago');
  });

  it('knows when a token has expired', () => {
    const over = token({ expiresAt: '2026-03-10T12:00:00Z' });
    expect(isExpired(over, now)).toBe(true);
    expect(tokenLine(over, now)).toContain('expired 10 Mar');
    expect(isExpired(token({ expiresAt: '2026-03-10T12:00:01Z' }), now)).toBe(false);
  });
});
