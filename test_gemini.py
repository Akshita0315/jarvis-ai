
import os
from dotenv import load_dotenv
from google import genai

# Load environment variables from .env
load_dotenv()

# Check whether the API key exists
if not os.getenv("GEMINI_API_KEY"):
    raise ValueError("Gemini API key not found. Check your .env file.")

# Initialize Gemini
client = genai.Client()

# Send a test prompt
response = client.models.generate_content(
    model="gemini-3.5-flash-lite",
    contents="Introduce yourself as JARVIS in one sentence."
)

print("\nJARVIS RESPONSE:")
print(response.text)
