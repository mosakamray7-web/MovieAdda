import os
from fastapi import FastAPI, HTTPException, Query
from fastapi.middleware.cors import CORSMiddleware

app = FastAPI(
    title="MovieAdda MovieBox Gateway",
    version="0.1.0",
    description="Separate MovieBox backend for the MovieAdda Android app."
)

# Restrict origins in production with ALLOWED_ORIGINS.
_origins = [x.strip() for x in os.getenv("ALLOWED_ORIGINS", "").split(",") if x.strip()]
app.add_middleware(
    CORSMiddleware,
    allow_origins=_origins or ["https://movieadda.example"],
    allow_credentials=False,
    allow_methods=["GET"],
    allow_headers=["Authorization", "Content-Type"],
)

@app.get("/")
def root():
    return {"service": "MovieAdda MovieBox Gateway", "status": "ok", "docs": "/docs"}

@app.get("/health")
def health():
    return {"status": "healthy"}

@app.get("/search")
def search(q: str = Query(..., min_length=1, max_length=150)):
    # The provider's documented, authorized API authentication contract
    # must be configured before forwarding requests.
    if not os.getenv("MOVIEBOX_API_BASE") or not os.getenv("MOVIEBOX_API_TOKEN"):
        raise HTTPException(
            status_code=503,
            detail="MovieBox provider credentials/configuration are not set."
        )
    raise HTTPException(
        status_code=501,
        detail="Provider API adapter is not enabled yet. Configure the provider-issued API contract first."
    )
