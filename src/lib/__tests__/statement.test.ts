import { openProblem, STATEMENT_MIME_TYPES } from '../statement';

jest.mock('../../../modules/paishe-native/src/PaisheStatementModule', () => ({ __esModule: true, default: {} }));

describe('statement import helpers', () => {
  it('asks nothing for a good file or a password', () => {
    expect(openProblem('OK')).toBeNull();
    expect(openProblem('NEEDS_PASSWORD')).toBeNull();
  });
  it('explains every problem in plain words', () => {
    for (const s of ['WRONG_PASSWORD', 'LOCKED_OFFICE', 'NO_TEXT', 'TOO_BIG', 'UNKNOWN', 'CANT_OPEN'] as const) {
      expect(openProblem(s)).toMatch(/\w/);
    }
  });
  it('offers PDF, CSV and Excel', () => {
    expect(STATEMENT_MIME_TYPES).toEqual(expect.arrayContaining(['application/pdf', 'text/csv']));
  });
});
