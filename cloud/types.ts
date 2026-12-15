export interface Env {
  DB: D1Database;
  LIVE: DurableObjectNamespace;
  RESEND_API_KEY?: string;
  EMAIL_FROM?: string;
}
