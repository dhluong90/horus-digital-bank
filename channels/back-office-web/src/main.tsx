import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from './App';
import { AuthProvider } from './auth/AuthContext';
import './styles/app.css';

// Server state lives only in memory: the operator's data is never persisted by the app.
const queryClient = new QueryClient({ defaultOptions: { queries: { staleTime: 5_000, retry: (n, e) => n < 1 && !(e instanceof Error && 'status' in e && [401, 403, 404].includes(Number((e as { status: number }).status))), refetchOnWindowFocus: true } } });

createRoot(document.getElementById('root') as HTMLElement).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <AuthProvider>
        <App />
      </AuthProvider>
    </QueryClientProvider>
  </StrictMode>,
);
