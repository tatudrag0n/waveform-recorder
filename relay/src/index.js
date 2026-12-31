// utAIte WR-25 remote MCP relay: Worker + Durable Object entry point.
//
// Only the default handler and the Durable Object classes may be exported
// from the entry module; the Workers runtime rejects other named exports.
// All logic lives in ./core.js so it can be unit-tested under Node.

import { fetchHandler, UtaiteRelay, IpRateLimiter } from "./core.js";

export { UtaiteRelay, IpRateLimiter };
export default fetchHandler;
