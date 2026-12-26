import { forwardNodeRequest } from "./_bridge.mjs";

export default async function handler(req, res) {
    return await forwardNodeRequest(req, res, {
        platform: "vercel-fluid",
        defaultTriggerSource: "vercel_health"
    });
}
