export async function isServiceRoleAuthorized(
    req: Request,
    supabaseUrl: string,
    supabaseServiceKey: string
): Promise<boolean> {
    const authHeader = (req.headers.get("authorization") ?? "").trim();
    const apiKeyHeader = (req.headers.get("apikey") ?? "").trim();
    const bearerToken = authHeader.toLowerCase().startsWith("bearer ")
        ? authHeader.slice(7).trim()
        : "";

    const secretKeysRaw = Deno.env.get("SUPABASE_SECRET_KEYS") ?? "";
    const validSecrets = new Set(
        [supabaseServiceKey, ...secretKeysRaw.split(",")]
            .map((s) => s.trim())
            .filter((s) => s.length > 0)
    );

    if ((bearerToken && validSecrets.has(bearerToken)) || (apiKeyHeader && validSecrets.has(apiKeyHeader))) {
        return true;
    }

    const candidate = bearerToken || apiKeyHeader;
    if (!candidate || candidate.split(".").length !== 3) {
        return false;
    }

    try {
        const res = await fetch(`${supabaseUrl}/auth/v1/admin/users?page=1&per_page=1`, {
            method: "GET",
            headers: {
                "apikey": candidate,
                "Authorization": `Bearer ${candidate}`
            },
            signal: AbortSignal.timeout(4000)
        });
        await res.body?.cancel();
        return res.status === 200;
    } catch {
        return false;
    }
}
