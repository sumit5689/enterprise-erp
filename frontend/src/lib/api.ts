const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080";

export type ApiError = { message: string; status: number };

export function getAccessToken() {
  if (typeof window === "undefined") return null;
  return window.localStorage.getItem("erp_access_token");
}
export function setAccessToken(token: string) {
  window.localStorage.setItem("erp_access_token", token);
}
export function clearAccessToken() {
  if (typeof window !== "undefined") window.localStorage.removeItem("erp_access_token");
}

async function request<T>(path: string, init: RequestInit = {}, retry = true): Promise<T> {
  const token = getAccessToken();
  const headers = new Headers(init.headers);
  if (init.body && !headers.has("Content-Type")) headers.set("Content-Type", "application/json");
  if (token) headers.set("Authorization", `Bearer ${token}`);
  let response = await fetch(`${API_BASE}${path}`, { ...init, headers, credentials: "include", cache: "no-store" });
  if (response.status === 401 && retry && path !== "/api/v1/auth/login" && path !== "/api/v1/auth/refresh") {
    const refreshed = await fetch(`${API_BASE}/api/v1/auth/refresh`, { method: "POST", credentials: "include" });
    if (refreshed.ok) {
      const data = await refreshed.json();
      if (data.accessToken) setAccessToken(data.accessToken);
      return request<T>(path, init, false);
    }
    clearAccessToken();
  }
  if (!response.ok) {
    let message = `Request failed (${response.status})`;
    try { const data = await response.json(); message = data.message ?? data.detail ?? data.error ?? message; } catch {}
    throw { message, status: response.status } satisfies ApiError;
  }
  if (response.status === 204) return undefined as T;
  return response.json() as Promise<T>;
}

export const api = {
  get: <T>(path: string) => request<T>(path),
  post: <T>(path: string, body: unknown) => request<T>(path, { method: "POST", body: JSON.stringify(body) }),
  patch: <T>(path: string, body: unknown) => request<T>(path, { method: "PATCH", body: JSON.stringify(body) }),
  delete: <T>(path: string) => request<T>(path, { method: "DELETE" }),
  login: (body: { email: string; password: string; tenantSlug: string }) =>
    request<{ accessToken: string; [key: string]: unknown }>("/api/v1/auth/login", { method: "POST", body: JSON.stringify(body) }, false),
  logout: () => request<{ message: string }>("/api/v1/auth/logout", { method: "POST" }),
};
