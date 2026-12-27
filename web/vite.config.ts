import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// The API is proxied, so the page needs no CORS setup on the backend.
const api = process.env.HERALD_API ?? 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: { '/v1': api, '/sim': api },
  },
});
