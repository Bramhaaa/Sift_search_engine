"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useState } from "react";
import { Moon, Sun } from "lucide-react";

const NAV_ITEMS = [
  { href: "/", label: "Search" },
  { href: "/cluster", label: "Cluster" },
  { href: "/chaos", label: "Chaos" },
  { href: "/benchmarks", label: "Benchmarks" },
  { href: "/architecture", label: "Architecture" },
];

export function NavBar() {
  const pathname = usePathname();
  const [dark, setDark] = useState(false);

  useEffect(() => {
    const saved = localStorage.getItem("sift-theme");
    const prefersDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
    const isDark = saved ? saved === "dark" : prefersDark;
    setDark(isDark);
    document.documentElement.classList.toggle("dark", isDark);
  }, []);

  const toggleTheme = () => {
    const next = !dark;
    setDark(next);
    document.documentElement.classList.toggle("dark", next);
    localStorage.setItem("sift-theme", next ? "dark" : "light");
  };

  return (
    <header className="sticky top-0 z-30 border-b border-[var(--border)] bg-[var(--surface)]/95 backdrop-blur">
      <div className="max-w-5xl mx-auto px-4 sm:px-6 h-14 flex items-center justify-between gap-4">
        <div className="flex items-center gap-6">
          <Link href="/" className="flex items-center gap-2 font-semibold tracking-tight text-base">
            <span className="inline-block w-2.5 h-2.5 rounded-sm bg-blue-600 dark:bg-blue-400" />
            <span>Sift</span>
          </Link>
          <nav className="flex items-center gap-1 text-sm overflow-x-auto" aria-label="Primary">
            {NAV_ITEMS.map((item) => {
              const active = pathname === item.href;
              return (
                <Link
                  key={item.href}
                  href={item.href}
                  className={`px-2.5 py-1.5 rounded-md transition-colors whitespace-nowrap ${
                    active
                      ? "bg-blue-600/10 text-blue-700 dark:text-blue-400 font-medium"
                      : "text-[var(--muted)] hover:text-[var(--ink)]"
                  }`}
                >
                  {item.label}
                </Link>
              );
            })}
          </nav>
        </div>
        <button
          onClick={toggleTheme}
          aria-label="Toggle color theme"
          className="p-2 rounded-md border border-[var(--border)] text-[var(--muted)] hover:text-[var(--ink)]"
        >
          {dark ? <Sun className="w-4 h-4" /> : <Moon className="w-4 h-4" />}
        </button>
      </div>
    </header>
  );
}
