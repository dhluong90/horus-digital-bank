import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it } from 'vitest';
import { RepeatScreen } from './When';
import type { Schedule } from './schedule';

const schedule: Schedule = { date: '2027-01-05', repeat: 'MONTHLY', ends: { by: 'date', date: '' } };

it('repeats the chosen end day in the words of the app under the date field', async () => {
  let now = schedule;
  const { rerender } = render(<RepeatScreen schedule={now} onChange={(s) => (now = s)} onBack={() => undefined} />);
  expect(screen.queryByTestId('ends-date-words')).toBeNull();
  await userEvent.type(screen.getByLabelText('End date'), '2027-01-09');
  rerender(<RepeatScreen schedule={{ ...schedule, ends: { by: 'date', date: '2027-01-09' } }} onChange={() => undefined} onBack={() => undefined} />);
  expect(screen.getByTestId('ends-date-words')).toHaveTextContent('Sat, 9 Jan 2027');
});
