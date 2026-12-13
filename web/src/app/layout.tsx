import type { Metadata } from "next";
import { IBM_Plex_Sans, IBM_Plex_Mono } from "next/font/google";
import "./globals.css";
import { NavBar } from "@/components/NavBar";

const plexSans = IBM_Plex_Sans({
  subsets: ["latin"],
  weight: ["400", "500", "600", "700"],
  variable: "--font-ibm-plex-sans",
});

const plexMono = IBM_Plex_Mono({
  subsets: ["latin"],
  weight: ["400", "500", "600"],
  variable: "--font-ibm-plex-mono",
});

export const metadata: Metadata = {
  title: "Sift — Distributed Full-Text Search Engine",
  description:
    "Interactive playground for Sift, a from-scratch Java 21 distributed search engine with immutable segments, Block-Max WAND, DFS global BM25, and epoch-fenced replication.",
  openGraph: {
    title: "Sift — Distributed Full-Text Search Engine",
    description:
      "Search, inspect BM25 scoring, explore shard topology, inject node failures, and compare benchmarks against Apache Lucene 9.",
    type: "website",
  },
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en" className={`${plexSans.variable} ${plexMono.variable}`} suppressHydrationWarning>
      <body className="font-sans antialiased min-h-screen flex flex-col">
        <NavBar />
        <main className="flex-1 w-full max-w-5xl mx-auto px-4 sm:px-6 py-6">
          {children}
        </main>
        <footer className="border-t border-[var(--border)] py-4 text-xs text-[var(--muted)]">
          <div className="max-w-5xl mx-auto px-4 sm:px-6 flex flex-wrap justify-between gap-2">
            <span>Sift Distributed Search Engine · Java 21 · Zero Lucene in engine path</span>
            <span className="font-mono">BM25 + Block-Max WAND + DFS Global IDF</span>
          </div>
        </footer>
      </body>
    </html>
  );
}
