"use client";

import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { api, clearAccessToken, getAccessToken, setAccessToken } from "@/lib/api";
import { Building2, ChevronDown, CircleHelp, Command, LayoutDashboard, LogOut, Menu, Network, Settings2, ShieldCheck, Users, UserRound, X } from "lucide-react";

const nav = [
  { label: "Overview", href: "/dashboard", icon: LayoutDashboard },
  { label: "Companies", href: "/companies", icon: Building2 },
  { label: "Branches", href: "/branches", icon: Network },
  { label: "Users & access", href: "/users", icon: ShieldCheck },
  { label: "Employees", href: "/employees", icon: Users },
];

export function AppShell({ children }: { children: React.ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const [ready, setReady] = useState(false);
  const [mobileOpen, setMobileOpen] = useState(false);
  const [identity, setIdentity] = useState<{ userId?: string; permissions?: string[] } | null>(null);

  useEffect(() => {
    let active = true;
    async function check() {
      try {
        if (!getAccessToken()) {
          const refreshed = await fetch(`${process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080"}/api/v1/auth/refresh`, { method: "POST", credentials: "include" });
          if (refreshed.ok) {
            const data = await refreshed.json();
            if (data.accessToken) setAccessToken(data.accessToken);
          }
        }
        const me = await api.get<{ userId: string; permissions: string[] }>("/api/v1/auth/me");
        if (active) { setIdentity(me); setReady(true); }
      } catch {
        clearAccessToken();
        router.replace("/login");
      }
    }
    check();
    return () => { active = false; };
  }, [router]);

  async function signOut() {
    try { await api.logout(); } catch {}
    clearAccessToken();
    router.replace("/login");
  }

  if (!ready) return <div className="grid min-h-screen place-items-center bg-[#f5f7fb] text-sm text-slate-500">Loading your workspace…</div>;

  const sidebar = <aside className="flex h-full flex-col border-r border-slate-200 bg-white">
    <div className="flex h-[76px] items-center gap-3 border-b border-slate-100 px-6">
      <div className="grid h-10 w-10 place-items-center rounded-xl bg-indigo-600 text-white shadow-lg shadow-indigo-200"><Command size={20}/></div>
      <div><p className="font-bold tracking-tight text-slate-900">Nexora ERP</p><p className="text-[11px] font-medium uppercase tracking-[.16em] text-slate-400">Enterprise workspace</p></div>
    </div>
    <div className="px-4 pt-6"><p className="px-3 pb-3 text-[10px] font-bold uppercase tracking-[.18em] text-slate-400">Workspace</p>
      <nav className="space-y-1">{nav.map(item => { const Icon = item.icon; const active = pathname === item.href; return <Link key={item.href} href={item.href} onClick={() => setMobileOpen(false)} className={`flex items-center gap-3 rounded-xl px-3 py-2.5 text-sm font-medium transition ${active ? "bg-indigo-50 text-indigo-700" : "text-slate-600 hover:bg-slate-50 hover:text-slate-900"}`}><Icon size={18}/>{item.label}{active && <span className="ml-auto h-1.5 w-1.5 rounded-full bg-indigo-600"/>}</Link>; })}</nav>
    </div>
    <div className="mt-auto p-4"><div className="rounded-2xl bg-slate-50 p-4"><div className="flex items-center gap-2 text-xs font-semibold text-slate-700"><CircleHelp size={15}/> Need a hand?</div><p className="mt-2 text-xs leading-5 text-slate-500">Your workspace is being set up. More ERP modules are on the way.</p><Link href="/dashboard" className="mt-3 inline-flex text-xs font-semibold text-indigo-600">Explore overview →</Link></div></div>
  </aside>;

  return <div className="min-h-screen bg-[#f5f7fb] text-slate-900">
    <div className="fixed inset-y-0 left-0 z-40 hidden w-[258px] lg:block">{sidebar}</div>
    {mobileOpen && <div className="fixed inset-0 z-50 lg:hidden"><button aria-label="Close menu" onClick={() => setMobileOpen(false)} className="absolute inset-0 bg-slate-950/30"/><div className="relative h-full w-[280px]">{sidebar}<button onClick={() => setMobileOpen(false)} className="absolute right-3 top-5 rounded-lg p-2 text-slate-500"><X size={18}/></button></div></div>}
    <div className="lg:pl-[258px]">
      <header className="sticky top-0 z-30 flex h-[76px] items-center justify-between border-b border-slate-200/80 bg-white/90 px-5 backdrop-blur-xl sm:px-8">
        <div className="flex items-center gap-3"><button onClick={() => setMobileOpen(true)} className="rounded-lg p-2 text-slate-600 hover:bg-slate-100 lg:hidden"><Menu size={20}/></button><div><p className="text-sm font-semibold text-slate-800">{nav.find(n => n.href === pathname)?.label ?? "Workspace"}</p><p className="hidden text-xs text-slate-400 sm:block">Manage your business from one place</p></div></div>
        <div className="flex items-center gap-3"><div className="hidden text-right sm:block"><p className="text-xs font-semibold text-slate-800">Workspace administrator</p><p className="text-[11px] text-slate-400">{identity?.userId?.slice(0, 8) ?? "Authenticated"}</p></div><div className="grid h-9 w-9 place-items-center rounded-full bg-indigo-100 text-xs font-bold text-indigo-700">AD</div><button onClick={signOut} title="Sign out" className="rounded-lg p-2 text-slate-500 hover:bg-slate-100 hover:text-rose-600"><LogOut size={18}/></button></div>
      </header>
      <main className="mx-auto max-w-[1440px] p-5 sm:p-8">{children}</main>
    </div>
  </div>;
}
