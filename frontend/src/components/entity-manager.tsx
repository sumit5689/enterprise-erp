"use client";

import { FormEvent, useCallback, useEffect, useState } from "react";
import { api, ApiError } from "@/lib/api";
import { Plus, RefreshCw, Search, X, Pencil, Trash2, Users, Building2, GitBranch, BriefcaseBusiness } from "lucide-react";

export type Field = { name: string; label: string; type?: "text" | "email" | "date" | "select" | "textarea"; required?: boolean; options?: string[]; placeholder?: string; createOnly?: boolean };
export type Column = { key: string; label: string };
export function EntityManager({ title, description, endpoint, fields, columns, searchPlaceholder = "Search records", canDelete = false, idKey = "id", toggleMembershipStatus = false }: {
  title: string; description: string; endpoint: string; fields: Field[]; columns: Column[];
  searchPlaceholder?: string; canDelete?: boolean; idKey?: string; toggleMembershipStatus?: boolean;
}) {
  const [items, setItems] = useState<Record<string, unknown>[]>([]);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const [query, setQuery] = useState("");
  const [modal, setModal] = useState(false);
  const [editing, setEditing] = useState<Record<string, unknown> | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [page, setPage] = useState(0);
  const [total, setTotal] = useState(0);

  const load = useCallback(async () => {
    setLoading(true); setError("");
    try {
      const params = new URLSearchParams({ page: String(page), size: "20" });
      if (query.trim()) params.set("search", query.trim());
      const result = await api.get<Record<string, unknown> | Record<string, unknown>[]>(`${endpoint}?${params.toString()}`);
      if (Array.isArray(result)) { setItems(result); setTotal(result.length); }
      else {
        const rows = Array.isArray(result.items) ? result.items as Record<string, unknown>[] : [];
        setItems(rows); setTotal(Number(result.total ?? rows.length));
      }
    } catch (e) { setError((e as ApiError).message ?? "Could not load records"); }
    finally { setLoading(false); }
  }, [endpoint, page, query]);

  useEffect(() => { const timer = setTimeout(() => { load(); }, 250); return () => clearTimeout(timer); }, [load]);

  function openCreate() {
    setEditing(null);
    const initial: Record<string, string> = {};
    fields.forEach(f => { initial[f.name] = f.name === "employmentType" ? "FULL_TIME" : f.name === "status" ? "ACTIVE" : ""; });
    setValues(initial); setModal(true);
  }
  function openEdit(item: Record<string, unknown>) {
    setEditing(item);
    const next: Record<string, string> = {};
    fields.filter(f => !f.createOnly).forEach(f => {
      const value = item[f.name];
      next[f.name] = value == null ? "" : Array.isArray(value) ? value.join(",") : String(value);
    });
    setValues(next); setModal(true);
  }
  function payload() {
    const result: Record<string, unknown> = {};
    fields.filter(f => !(editing && f.createOnly)).forEach(f => {
      const value = values[f.name]?.trim() ?? "";
      if (!value) { if (f.name === "roleIds") { if (!editing) result[f.name] = []; } else result[f.name] = null; return; }
      if (f.name === "roleIds") result[f.name] = value.split(",").map(v => v.trim()).filter(Boolean);
      else result[f.name] = value;
    });
    return result;
  }
  async function submit(event: FormEvent) {
    event.preventDefault(); setSaving(true); setError("");
    try {
      if (editing?.[idKey]) await api.patch(`${endpoint}/${editing[idKey]}`, payload());
      else await api.post(endpoint, payload());
      setModal(false); await load();
    } catch (e) { setError((e as ApiError).message ?? "Save failed"); }
    finally { setSaving(false); }
  }
  async function toggleStatus(item: Record<string, unknown>) {
    try { await api.patch(`${endpoint}/${item[idKey]}/status`, { status: item.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE" }); await load(); }
    catch (e) { setError((e as ApiError).message ?? "Status update failed"); }
  }
  async function remove(item: Record<string, unknown>) {
    if (!item[idKey] || !window.confirm("Delete this record? This action cannot be undone.")) return;
    try { await api.delete(`${endpoint}/${item[idKey]}`); await load(); }
    catch (e) { setError((e as ApiError).message ?? "Delete failed"); }
  }

  return <section>
    <div className="mb-7 flex flex-wrap items-end justify-between gap-4"><div><div className="mb-2 flex items-center gap-2 text-xs font-bold uppercase tracking-[.16em] text-indigo-600"><span className="h-1.5 w-1.5 rounded-full bg-indigo-600"/> Administration</div><h1 className="text-3xl font-bold tracking-tight text-slate-900">{title}</h1><p className="mt-2 max-w-2xl text-sm leading-6 text-slate-500">{description}</p></div><button onClick={openCreate} className="inline-flex items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2.5 text-sm font-semibold text-white shadow-lg shadow-indigo-200 transition hover:bg-indigo-700"><Plus size={17}/> Add {title.replace(/s$/, "")}</button></div>
    <div className="mb-4 flex flex-wrap items-center justify-between gap-3"><div className="relative w-full max-w-sm"><Search size={17} className="absolute left-3 top-1/2 -translate-y-1/2 text-slate-400"/><input value={query} onChange={e => {setPage(0);setQuery(e.target.value);}} placeholder={searchPlaceholder} className="h-11 w-full rounded-xl border border-slate-200 bg-white pl-10 pr-4 text-sm outline-none transition focus:border-indigo-400 focus:ring-4 focus:ring-indigo-50"/></div><button onClick={load} className="inline-flex items-center gap-2 rounded-lg border border-slate-200 bg-white px-3 py-2.5 text-xs font-semibold text-slate-600 hover:bg-slate-50"><RefreshCw size={14}/> Refresh</button></div>
    {error && <div className="mb-4 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700">{error}</div>}
    <div className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm"><div className="overflow-x-auto"><table className="w-full min-w-[680px] text-left text-sm"><thead className="bg-slate-50 text-[11px] font-bold uppercase tracking-wider text-slate-400"><tr>{columns.map(c=><th key={c.key} className="px-5 py-4">{c.label}</th>)}<th className="px-5 py-4 text-right">Actions</th></tr></thead><tbody className="divide-y divide-slate-100">{loading ? <tr><td colSpan={columns.length+1} className="px-5 py-12 text-center text-slate-400">Loading records…</td></tr> : items.length === 0 ? <tr><td colSpan={columns.length+1} className="px-5 py-14 text-center"><div className="mx-auto mb-3 grid h-11 w-11 place-items-center rounded-2xl bg-slate-100 text-slate-400"><BriefcaseBusiness size={20}/></div><p className="font-semibold text-slate-700">No records found</p><p className="mt-1 text-xs text-slate-400">Add your first record to get started.</p></td></tr> : items.map((item,i)=><tr key={String(item.id ?? i)} className="transition hover:bg-slate-50/70">{columns.map(c=><td key={c.key} className="max-w-[260px] px-5 py-4 text-slate-600"><span className="block truncate">{format(item[c.key])}</span></td>)}<td className="px-5 py-4"><div className="flex justify-end gap-1">{toggleMembershipStatus && <button onClick={()=>toggleStatus(item)} title={item.status === "ACTIVE" ? "Suspend membership" : "Activate membership"} className={`rounded-lg px-2 text-[11px] font-semibold ${item.status === "ACTIVE" ? "text-amber-600 hover:bg-amber-50" : "text-emerald-600 hover:bg-emerald-50"}`}>{item.status === "ACTIVE" ? "Suspend" : "Activate"}</button>}<button onClick={()=>openEdit(item)} title="Edit" className="rounded-lg p-2 text-slate-400 hover:bg-indigo-50 hover:text-indigo-600"><Pencil size={15}/></button>{canDelete && <button onClick={()=>remove(item)} title="Delete" className="rounded-lg p-2 text-slate-400 hover:bg-rose-50 hover:text-rose-600"><Trash2 size={15}/></button>}</div></td></tr>)}</tbody></table></div><div className="flex items-center justify-between border-t border-slate-100 px-5 py-3 text-xs text-slate-400"><span>{items.length} shown · {total} total</span><div className="flex gap-2"><button disabled={page===0} onClick={()=>setPage(p=>p-1)} className="rounded-lg border border-slate-200 px-3 py-1.5 disabled:opacity-40">Previous</button><button disabled={(page+1)*20>=total} onClick={()=>setPage(p=>p+1)} className="rounded-lg border border-slate-200 px-3 py-1.5 disabled:opacity-40">Next</button></div></div></div>
    {modal && <div className="fixed inset-0 z-50 grid place-items-center overflow-y-auto bg-slate-950/40 p-4 backdrop-blur-sm"><div className="my-8 w-full max-w-2xl rounded-2xl bg-white shadow-2xl"><div className="flex items-center justify-between border-b border-slate-100 px-6 py-5"><div><h2 className="font-bold text-slate-900">{editing ? "Update" : "Create"} {title.replace(/s$/, "")}</h2><p className="mt-1 text-xs text-slate-400">Fields marked with * are required.</p></div><button onClick={()=>setModal(false)} className="rounded-lg p-2 text-slate-400 hover:bg-slate-100"><X size={18}/></button></div><form onSubmit={submit} className="grid gap-4 p-6 sm:grid-cols-2">{fields.filter(f => !(editing && f.createOnly)).map(f=><label key={f.name} className={f.type==="textarea"?"sm:col-span-2":"block"}><span className="mb-1.5 block text-xs font-semibold text-slate-600">{f.label}{f.required?" *":""}</span>{f.type==="select" ? <select required={f.required} value={values[f.name]??""} onChange={e=>setValues(v=>({...v,[f.name]:e.target.value}))} className="h-11 w-full rounded-xl border border-slate-200 bg-white px-3 text-sm outline-none focus:border-indigo-400"><option value="">Select…</option>{(f.options??[]).map(o=><option key={o} value={o}>{o.replaceAll("_"," ")}</option>)}</select> : f.type==="textarea" ? <textarea required={f.required} value={values[f.name]??""} onChange={e=>setValues(v=>({...v,[f.name]:e.target.value}))} placeholder={f.placeholder} rows={3} className="w-full rounded-xl border border-slate-200 p-3 text-sm outline-none focus:border-indigo-400"/> : <input required={f.required} type={f.type??"text"} value={values[f.name]??""} onChange={e=>setValues(v=>({...v,[f.name]:e.target.value}))} placeholder={f.placeholder} className="h-11 w-full rounded-xl border border-slate-200 px-3 text-sm outline-none focus:border-indigo-400"/>}</label>)}<div className="flex justify-end gap-2 border-t border-slate-100 pt-4 sm:col-span-2"><button type="button" onClick={()=>setModal(false)} className="rounded-xl border border-slate-200 px-4 py-2.5 text-sm font-semibold text-slate-600">Cancel</button><button disabled={saving} className="rounded-xl bg-indigo-600 px-5 py-2.5 text-sm font-semibold text-white disabled:opacity-50">{saving?"Saving…":"Save changes"}</button></div></form></div></div>}
  </section>;
}
function format(value: unknown) { if (value == null || value === "") return "—"; if (Array.isArray(value)) return value.join(", "); if (typeof value === "string" && value.includes("T")) return new Date(value).toLocaleDateString(); return String(value); }
