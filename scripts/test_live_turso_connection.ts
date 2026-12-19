import { normalizeTursoHttpUrl, executeTursoPipeline, ensureTursoArchiveSchema } from "../supabase/functions/_shared/tursoArchive.ts";

const rawUrl = "libsql://futurepluse-suwahas173.aws-ap-southeast-1.turso.io";
const authToken = "eyJhbGciOiJFZERTQSIsInR5cCI6IkpXVCJ9.eyJhIjoicnciLCJpYXQiOjE3OTc0ODk0NjYsImlkIjoiMDFhMjgyYjgtNjQwMS03MWUwLWI5NWUtMjgyYjM2ZDMyNDY0Iiwia2lkIjoidDFuV1lXMUJraGhlekp3VXhuclJZT1Q5SkNhX3lFbzU3SjdfSVhiRlh4USIsInJpZCI6IjVlNzVjNjU2LTZlOWMtNGM2Yi1hMzBkLTRkNGU4ZWQ3YWFhMyJ9.feQkpMZpt9kmK5kOi0zW5q0zqZT1N3X70FKGjIlbz9NNaLMw34NsIHVJKJfu8O9DBc-cy8fqCh2c_9DI430dDg";

async function testLiveTurso() {
    console.log("Testing live connection to Turso database...");
    const httpBaseUrl = normalizeTursoHttpUrl(rawUrl);
    const config = { httpBaseUrl, authToken };

    try {
        console.log(`Normalized Turso URL: ${httpBaseUrl}`);
        await ensureTursoArchiveSchema(config);
        console.log("SUCCESS: Turso archive schema ensured successfully on live database!");

        const res = await executeTursoPipeline(config, [
            { sql: "SELECT COUNT(*) AS cnt FROM sqlite_master" }
        ]);
        console.log("SUCCESS: Turso query executed successfully:", res);
    } catch (err) {
        console.error("FAIL: Turso live connection error:", err);
        process.exit(1);
    }
}

await testLiveTurso();
