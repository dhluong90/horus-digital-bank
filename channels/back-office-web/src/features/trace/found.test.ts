import { expect, it } from 'vitest';
import { foundWords } from './found';

it('counts one payment as one, and many as many', () => {
  expect(foundWords(1)).toBe('1 payment found');
  expect(foundWords(3)).toBe('3 payments found, newest first.');
});
