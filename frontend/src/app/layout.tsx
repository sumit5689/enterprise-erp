import type { Metadata } from "next";
import "./globals.css";
export const metadata: Metadata = { title: "Enterprise ERP", description: "Multi-tenant enterprise resource planning platform" };
export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) { return <html lang="en"><body>{children}</body></html>; }
