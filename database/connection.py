import os
from dotenv import load_dotenv
from pymongo import MongoClient
from pymongo.server_api import ServerApi

load_dotenv()

MONGODB_URI = os.getenv("MONGODB_URI")

if not MONGODB_URI:
    raise RuntimeError("MONGODB_URI is missing from .env")

client = MongoClient(
    MONGODB_URI,
    server_api=ServerApi("1"),
    serverSelectionTimeoutMS=10000
)

db = client["jarvis_db"]

users_collection = db["users"]
conversations_collection = db["conversations"]
messages_collection = db["messages"]
memories_collection = db["memories"]
tasks_collection = db["tasks"]

# How commands on the laptop went. See backend/learning.py.
episodes_collection = db["episodes"]

# Phones that may use the phone API, and the code that adds one.
phones_collection = db["phones"]
pairing_collection = db["phone_pairing"]


def test_connection():
    client.admin.command("ping")
    print("Successfully connected to MongoDB Atlas!")