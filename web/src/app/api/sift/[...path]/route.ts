import { NextRequest, NextResponse } from "next/server";

const BACKEND_URL = process.env.SIFT_API_URL || "http://localhost:8080";
const TIMEOUT_MS = 2000;

async function proxyRequest(req: NextRequest, { params }: { params: Promise<{ path: string[] }> }) {
  const { path } = await params;
  const targetPath = path.join("/");
  const search = req.nextUrl.search;
  const url = `${BACKEND_URL}/api/v1/${targetPath}${search}`;

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);

  try {
    const init: RequestInit = {
      method: req.method,
      headers: {
        "Content-Type": "application/json",
        ...(req.headers.get("authorization") ? { Authorization: req.headers.get("authorization")! } : {}),
      },
      signal: controller.signal,
    };
    if (req.method !== "GET" && req.method !== "HEAD") {
      const body = await req.text();
      if (body) init.body = body;
    }

    const res = await fetch(url, init);
    const text = await res.text();
    return new NextResponse(text, {
      status: res.status,
      headers: {
        "Content-Type": res.headers.get("content-type") || "application/json",
        "X-Sift-Proxy": "live",
      },
    });
  } catch {
    return NextResponse.json(
      { code: "BACKEND_UNREACHABLE", message: "Live Sift cluster unreachable; use replay fallback" },
      { status: 503, headers: { "X-Sift-Proxy": "offline" } }
    );
  } finally {
    clearTimeout(timer);
  }
}

export const GET = proxyRequest;
export const POST = proxyRequest;
export const PUT = proxyRequest;
export const DELETE = proxyRequest;
