"use client";
import { FormEvent, useState } from "react";
import { useRouter } from "next/navigation";
import { api, setAccessToken, ApiError } from "@/lib/api";
import { ArrowRight, Eye, EyeOff, LockKeyhole, Mail, Building2 } from "lucide-react";

export default function LoginPage() {
  const router = useRouter();
  const [email,setEmail] = useState("");
  const [password,setPassword] = useState("");
  const [tenantSlug,setTenantSlug] = useState("demo");
  const [show,setShow] = useState(false);
  const [busy,setBusy] = useState(false);
  const [error,setError] = useState("");
  async function submit(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError("");
    try {
      const result = await api.login({email,password,tenantSlug});
      if (!result.accessToken) throw new Error("The authentication response did not contain an access token.");
      setAccessToken(result.accessToken); router.replace("/dashboard");
    } catch(e) { setError((e as ApiError).message ?? (e instanceof Error ? e.message : "Unable to sign in")); }
    finally { setBusy(false); }
  }
  return <main className="grid min-h-screen bg-[#f5f7fb] lg:grid-cols-[1.05fr_.95fr]">
    <section className="relative hidden overflow-hidden bg-[#111936] p-12 text-white lg:flex lg:flex-col lg:justify-between xl:p-16"><div className="absolute -right-32 -top-28 h-[500px] w-[500px] rounded-full border border-white/10"/><div className="absolute -right-12 top-20 h-[340px] w-[340px] rounded-full border border-white/10"/><div className="relative flex items-center gap-3"><div className="grid h-11 w-11 place-items-center rounded-xl bg-indigo-500"><Building2 size={22}/></div><span className="text-lg font-bold">Nexora ERP</span></div><div className="relative max-w-xl"><p className="mb-5 text-xs font-bold uppercase tracking-[.22em] text-indigo-300">Enterprise operations platform</p><h1 className="text-5xl font-bold leading-[1.12] tracking-tight xl:text-6xl">Clarity for every part of your business.</h1><p className="mt-6 max-w-lg text-base leading-8 text-slate-300">Bring your people, organization and operations into one connected workspace built for growing teams.</p><div className="mt-10 flex items-center gap-3 text-sm text-slate-300"><span className="h-2 w-2 rounded-full bg-emerald-400"/> Multi-tenant workspace · Secure access</div></div><p className="relative text-xs text-slate-500">© 2026 Nexora ERP · Enterprise workspace</p></section>
    <section className="flex items-center justify-center px-6 py-12"><div className="w-full max-w-md"><div className="mb-10 flex items-center gap-3 lg:hidden"><div className="grid h-10 w-10 place-items-center rounded-xl bg-indigo-600 text-white"><Building2 size={20}/></div><span className="font-bold text-slate-900">Nexora ERP</span></div><div className="mb-8"><p className="text-xs font-bold uppercase tracking-[.18em] text-indigo-600">Welcome back</p><h2 className="mt-3 text-3xl font-bold tracking-tight text-slate-900">Sign in to your workspace</h2><p className="mt-2 text-sm leading-6 text-slate-500">Enter your account details to continue to the ERP dashboard.</p></div>
      <form onSubmit={submit} className="space-y-5"><label className="block"><span className="mb-2 block text-xs font-semibold text-slate-600">Workspace / tenant slug</span><div className="relative"><Building2 size={17} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-slate-400"/><input required value={tenantSlug} onChange={e=>setTenantSlug(e.target.value)} className="h-12 w-full rounded-xl border border-slate-200 bg-white pl-10 pr-4 text-sm outline-none transition focus:border-indigo-400 focus:ring-4 focus:ring-indigo-50" placeholder="demo"/></div></label><label className="block"><span className="mb-2 block text-xs font-semibold text-slate-600">Email address</span><div className="relative"><Mail size={17} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-slate-400"/><input required type="email" value={email} onChange={e=>setEmail(e.target.value)} className="h-12 w-full rounded-xl border border-slate-200 bg-white pl-10 pr-4 text-sm outline-none transition focus:border-indigo-400 focus:ring-4 focus:ring-indigo-50" placeholder="you@company.com"/></div></label><label className="block"><span className="mb-2 block text-xs font-semibold text-slate-600">Password</span><div className="relative"><LockKeyhole size={17} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-slate-400"/><input required type={show?"text":"password"} value={password} onChange={e=>setPassword(e.target.value)} className="h-12 w-full rounded-xl border border-slate-200 bg-white pl-10 pr-12 text-sm outline-none transition focus:border-indigo-400 focus:ring-4 focus:ring-indigo-50" placeholder="Enter your password"/><button type="button" onClick={()=>setShow(v=>!v)} className="absolute right-3 top-1/2 -translate-y-1/2 p-1 text-slate-400">{show?<EyeOff size={17}/>:<Eye size={17}/>}</button></div></label>{error && <div className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700">{error}</div>}<button disabled={busy} className="flex h-12 w-full items-center justify-center gap-2 rounded-xl bg-indigo-600 text-sm font-semibold text-white shadow-lg shadow-indigo-200 transition hover:bg-indigo-700 disabled:opacity-60">{busy?"Signing in…": "Sign in"}{!busy&&<ArrowRight size={17}/>}</button></form><p className="mt-8 text-center text-xs leading-5 text-slate-400">Your session is protected with short-lived access tokens and secure refresh cookies.</p>
    </div></section>
  </main>;
}
