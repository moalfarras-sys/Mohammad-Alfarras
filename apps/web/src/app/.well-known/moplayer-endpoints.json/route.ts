import { NextResponse } from "next/server";

import { moplayerEndpointsEnvelope } from "@moalfarras/shared/moplayer-endpoints";

// The signed endpoint manifest for MoPlayer clients that support domain recovery.
// It only changes when the owner signs a new one, so it is built once per deployment.
export const dynamic = "force-static";

export function GET() {
  return NextResponse.json(moplayerEndpointsEnvelope, {
    headers: {
      "Cache-Control": "public, max-age=300, s-maxage=300",
      "Access-Control-Allow-Origin": "*",
    },
  });
}
