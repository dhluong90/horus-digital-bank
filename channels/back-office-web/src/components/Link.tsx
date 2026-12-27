import type { MouseEvent, ReactNode } from 'react';
import { navigate } from '../router';

/** A real anchor (keyboard, middle click and copy work) that moves without a page load on a plain click. */
export function Link({ to, className, children, onFollow, ...rest }: { to: string; className?: string; children: ReactNode; /** Runs on a plain click, before the move. */ onFollow?: () => void; 'aria-current'?: 'page'; 'aria-label'?: string; 'data-testid'?: string }) {
  const onClick = (e: MouseEvent<HTMLAnchorElement>) => {
    if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    onFollow?.();
    navigate(to);
  };
  return (
    <a href={to} className={className} onClick={onClick} {...rest}>
      {children}
    </a>
  );
}
