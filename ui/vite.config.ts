import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react()],
  // Read the repo's single .env. Vite only hands VITE_-prefixed variables to the browser, so the
  // collector's DATABASE_URL in the same file never reaches it.
  envDir: '..',
})
