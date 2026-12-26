import { handleExternalHttpRequest } from "./_runner.mjs";

export async function forwardNodeRequest(req, res, options = {}) {
    const proto = req.headers["x-forwarded-proto"] || "https";
    const host = req.headers["x-forwarded-host"] || req.headers.host || "localhost";
    const url = `${proto}://${host}${req.url || "/"}`;

    const headers = new Headers();
    for (const [key, val] of Object.entries(req.headers || {})) {
        if (Array.isArray(val)) {
            for (const v of val) headers.append(key, v);
        } else if (typeof val === "string") {
            headers.set(key, val);
        }
    }

    let bodyText;
    if (req.method !== "GET" && req.method !== "HEAD") {
        if (typeof req.body === "string") {
            bodyText = req.body;
        } else if (req.body && Buffer.isBuffer(req.body)) {
            bodyText = req.body.toString("utf8");
        } else if (req.body && typeof req.body === "object") {
            bodyText = JSON.stringify(req.body);
        } else {
            const chunks = [];
            for await (const chunk of req) {
                chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
            }
            bodyText = chunks.length > 0 ? Buffer.concat(chunks).toString("utf8") : undefined;
        }
    }

    const webReq = new Request(url, {
        method: req.method || "GET",
        headers,
        body: bodyText
    });

    const webResp = await handleExternalHttpRequest(webReq, {
        platform: options.platform || "vercel-fluid",
        defaultTriggerSource: options.defaultTriggerSource || "vercel_cron"
    });

    res.statusCode = webResp.status;
    webResp.headers.forEach((value, key) => {
        res.setHeader(key, value);
    });
    const out = await webResp.text();
    res.end(out);
}
