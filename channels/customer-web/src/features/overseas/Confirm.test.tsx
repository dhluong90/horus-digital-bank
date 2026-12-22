import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ConfirmBeneficiary } from './Confirm';

describe('the masked beneficiary', () => {
  it('shows what the bank returned and nothing it was not given', () => {
    const view = { caseVersion: 'v1', country: 'US', bank: 'BOFAUS3N', nameMasked: 'M*** G***', accountMasked: '***7890', creditAmount: { currency: 'USD', amountMinor: 100000 } };
    const { container } = render(<ConfirmBeneficiary view={view} debit={{ currency: 'SGD', amountMinor: 135620 }} changed={false} onConfirm={() => undefined} onCancel={() => undefined} />);
    expect(screen.getByText('M*** G***')).toBeInTheDocument();
    expect(screen.getByText('***7890')).toBeInTheDocument();
    expect(screen.getByText('BOFAUS3N')).toBeInTheDocument();
    expect(screen.getByText(/only part of their details/)).toBeInTheDocument();
    expect(screen.queryByText(/some details changed/i)).toBeNull();
    // No digest, reference or version is drawn.
    expect(container.textContent).not.toMatch(/v1|digest|OVERSEAS1/i);
  });
  it('says so when what was shown changed', () => {
    render(<ConfirmBeneficiary view={{ caseVersion: 'v2', nameMasked: 'M*** G***' }} debit={{ currency: 'SGD', amountMinor: 135620 }} changed onConfirm={() => undefined} onCancel={() => undefined} />);
    expect(screen.getByRole('alert')).toHaveTextContent('Some details changed. Please check them again.');
  });
});
