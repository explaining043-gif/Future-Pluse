export type WorkerInvocationStatus = "completed" | "failed" | "in_flight";

export interface WorkerInvocationOutcome {
    slot: number;
    status: WorkerInvocationStatus;
    httpStatus: number | null;
    errorMessage?: string;
}

export interface WorkerDispatchSummary {
    attempted: number;
    accepted: number;
    inFlight: number;
    completed: number;
    failed: number;
    outcomes: WorkerInvocationOutcome[];
}

export interface DurableBatchStateCounts {
    total: number;
    queued: number;
    claimed: number;
    retry: number;
    completed: number;
    failed: number;
}

export async function raceWorkerInvocationsWithWindow(
    tasks: Array<Promise<{ ok: boolean; status: number | null; errorMessage?: string }>>,
    windowMs = 1500
): Promise<{
    summary: WorkerDispatchSummary;
    backgroundPromise: Promise<unknown>;
}> {
    if (tasks.length === 0) {
        return {
            summary: {
                attempted: 0,
                accepted: 0,
                inFlight: 0,
                completed: 0,
                failed: 0,
                outcomes: []
            },
            backgroundPromise: Promise.resolve()
        };
    }

    const backgroundPromise = Promise.allSettled(tasks);

    const outcomes = await Promise.all(
        tasks.map((task, slot) =>
            Promise.race<WorkerInvocationOutcome>([
                task.then(
                    (res): WorkerInvocationOutcome => ({
                        slot,
                        status: res.ok ? "completed" : "failed",
                        httpStatus: res.status,
                        ...(res.errorMessage ? { errorMessage: res.errorMessage } : {})
                    }),
                    (err): WorkerInvocationOutcome => ({
                        slot,
                        status: "failed",
                        httpStatus: null,
                        errorMessage: err instanceof Error ? err.message : String(err)
                    })
                ),
                new Promise<WorkerInvocationOutcome>((resolve) =>
                    setTimeout(
                        () =>
                            resolve({
                                slot,
                                status: "in_flight",
                                httpStatus: null
                            }),
                        windowMs
                    )
                )
            ])
        )
    );

    const completed = outcomes.filter((o) => o.status === "completed").length;
    const failed = outcomes.filter((o) => o.status === "failed").length;
    const inFlight = outcomes.filter((o) => o.status === "in_flight").length;
    const accepted = completed + inFlight;

    return {
        summary: {
            attempted: tasks.length,
            accepted,
            inFlight,
            completed,
            failed,
            outcomes
        },
        backgroundPromise
    };
}

export function summarizeBatchStates(rows: Array<{ status?: string | null }> | null | undefined): DurableBatchStateCounts {
    const counts: DurableBatchStateCounts = {
        total: 0,
        queued: 0,
        claimed: 0,
        retry: 0,
        completed: 0,
        failed: 0
    };
    if (!Array.isArray(rows)) return counts;

    counts.total = rows.length;
    for (const row of rows) {
        const s = String(row?.status ?? "").toUpperCase();
        if (s === "QUEUED") counts.queued++;
        else if (s === "CLAIMED") counts.claimed++;
        else if (s === "RETRY") counts.retry++;
        else if (s === "COMPLETED") counts.completed++;
        else if (s === "FAILED") counts.failed++;
    }
    return counts;
}
