"""The API for the phone app, separate from backend/main.py on purpose.

Only this app may be reachable from outside the PC: every route except pairing
needs a phone's token, while the routes in backend/main.py need none.

    python -m uvicorn backend.phone.app:app --port 8001

The phone makes every request, so nothing here can start anything on it.
"""

import json

from typing import Any, Literal

from dotenv import load_dotenv

# Load .env before importing modules that read it
load_dotenv()

from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, Field

from backend.phone import devices
from backend.phone.assistant import Assistant, CommandError

MAX_RESULTS_LENGTH = 100_000

app = FastAPI(title="JARVIS phone", docs_url=None, redoc_url=None, openapi_url=None)

_assistant = None


def get_assistant():
    global _assistant
    _assistant = _assistant or Assistant()
    return _assistant


def paired_phone(authorization: str = Header(default="", max_length=200)):
    """Return (phone id, new token or None), or refuse the request."""

    scheme, _, token = authorization.partition(" ")
    phone = devices.authenticate(token) if scheme == "Bearer" else None

    if phone is None:
        raise HTTPException(status_code=401, detail="This phone is not paired.")

    return phone


# --------------------------------------------------
# REQUESTS
# --------------------------------------------------

class Request(BaseModel):
    model_config = ConfigDict(extra="forbid")


class PairRequest(Request):
    code: str = Field(min_length=1, max_length=20)
    name: str = Field(min_length=1, max_length=100)


class CommandRequest(Request):
    words: str = Field(min_length=1, max_length=2000)
    tools: list[str] = Field(max_length=100)
    now: str = Field(min_length=1, max_length=80)
    locked: bool
    keep_history: bool


class ToolAnswer(Request):
    id: str = Field(max_length=200)
    status: Literal["done", "dry_run", "refused", "failed"]
    message: str | None = Field(default=None, max_length=1000)
    data: dict[str, Any] = {}


class ResultsRequest(Request):
    results: list[ToolAnswer] = Field(min_length=1, max_length=50)


# --------------------------------------------------
# ROUTES
# --------------------------------------------------

@app.post("/phone/pair")
def pair(request: PairRequest):
    token = devices.pair(request.code, request.name)

    if token is None:
        raise HTTPException(
            status_code=403,
            detail="That code is wrong or too old. Make a new one on the PC.",
        )

    return {"token": token}


@app.get("/phone/status")
def status(phone=Depends(paired_phone)):
    return _with_token(phone, StreamingResponse(
        iter(["{}"]), media_type="application/json",
    ))


@app.post("/phone/commands")
async def start_command(
    request: CommandRequest,
    phone=Depends(paired_phone),
    assistant: Assistant = Depends(get_assistant),
):
    command = assistant.start(
        phone[0], request.words, request.tools, now=request.now,
        locked=request.locked, keep_history=request.keep_history,
    )
    return _stream(phone, assistant.run(command))


@app.post("/phone/commands/{command_id}/results")
async def add_results(
    command_id: str,
    request: ResultsRequest,
    phone=Depends(paired_phone),
    assistant: Assistant = Depends(get_assistant),
):
    answers = [answer.model_dump() for answer in request.results]

    if len(json.dumps(answers)) > MAX_RESULTS_LENGTH:
        raise HTTPException(status_code=413, detail="That is too much text.")

    try:
        command = await assistant.resume(phone[0], command_id, answers)
    except CommandError as error:
        raise HTTPException(status_code=409, detail=str(error)) from None

    return _stream(phone, assistant.run(command))


def _stream(phone, events):
    """One JSON object per line, sent as soon as it exists."""

    async def lines():
        async for event in events:
            yield json.dumps(event) + "\n"

    return _with_token(
        phone, StreamingResponse(lines(), media_type="application/x-ndjson"),
    )


def _with_token(phone, response):
    response.headers["Cache-Control"] = "no-store"

    if phone[1]:
        response.headers["X-Jarvis-Token"] = phone[1]

    return response
