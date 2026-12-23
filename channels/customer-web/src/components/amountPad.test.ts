import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createElement } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AmountFigure, AmountKeys, AmountPad, decimalPadding, groupTyped } from './AmountPad';

afterEach(cleanup);

describe('typed amount display', () => {
  it('completes the cents while typing: 1,250.5 reads 1,250.50', () => {
    expect(groupTyped('1250.5') + decimalPadding('1250.5', 'SGD')).toBe('1,250.50');
  });
  it('pads both cents after the point and nothing before it', () => {
    expect(decimalPadding('1250.', 'SGD')).toBe('00');
    expect(decimalPadding('1250', 'SGD')).toBe('');
    expect(decimalPadding('1250.25', 'SGD')).toBe('');
  });
  it('adds nothing for a currency without minor units', () => {
    expect(decimalPadding('5000', 'VND')).toBe('');
  });
});

describe('the split amount pad', () => {
  it('AmountFigure shows the typed figure with muted cent padding and no keypad', () => {
    const { container } = render(createElement(AmountFigure, { text: '1250.5', currency: 'SGD' }));
    expect(container.querySelector('.disp')?.textContent).toContain('1,250.50');
    expect(container.querySelector('.padzero')?.textContent).toBe('0');
    expect(container.querySelector('.keypad')).toBeNull();
  });

  it('AmountFigure shows a muted zero when nothing is typed', () => {
    const { container } = render(createElement(AmountFigure, { text: '', currency: 'SGD' }));
    expect(container.querySelector('.zero')?.textContent).toBe('0');
  });

  it('AmountKeys alone renders the keypad and turns a press into the next text', async () => {
    const onChange = vi.fn();
    const { container } = render(createElement(AmountKeys, { text: '12', currency: 'SGD', onChange }));
    expect(container.querySelector('.disp')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: '5' }));
    expect(onChange).toHaveBeenCalledWith('125');
  });

  it('AmountKeys disables the point for a currency without minor units', () => {
    render(createElement(AmountKeys, { text: '', currency: 'VND', onChange: vi.fn() }));
    const point = screen.getAllByRole('button').find((b) => b.textContent === '.');
    expect((point as HTMLButtonElement).disabled).toBe(true);
  });

  it('AmountPad is the figure and the keys together', () => {
    const { container } = render(createElement(AmountPad, { text: '7', currency: 'SGD', onChange: vi.fn() }));
    expect(container.querySelector('.disp')).not.toBeNull();
    expect(container.querySelector('.keypad')).not.toBeNull();
  });
});
