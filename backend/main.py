
from fastapi import FastAPI
from dotenv import load_dotenv

# Load .env before importing the chat module
load_dotenv()

from backend.chat import router as chat_router
from backend.learning import router as learning_router

app = FastAPI(
    title="JARVIS AI",
    description="Personal AI Assistant powered by Google Gemini",
    version="1.0.0"
)

# Register chat routes
app.include_router(chat_router)
app.include_router(learning_router)


@app.get("/")
async def home():
    return {
        "status": "online",
        "message": "Hello! I am Jarvis."
    }


@app.get("/health")
async def health():
    return {
        "status": "healthy"
    }
