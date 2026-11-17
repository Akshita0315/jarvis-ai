
import os
import time
from dotenv import load_dotenv
from openai import OpenAI

load_dotenv()

client = OpenAI(
    api_key=os.getenv("NVIDIA_API_KEY"),
    base_url="https://integrate.api.nvidia.com/v1",
    timeout=30.0,
    max_retries=0
)

MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"

try:
    print("Sending request to NVIDIA...")
    start = time.time()

    response = client.chat.completions.create(
        model=MODEL,
        messages=[
            {"role": "user", "content": "Hello JARVIS. Reply in one sentence."}
        ],
        max_tokens=60,
        extra_body={
        "chat_template_kwargs": {
            "enable_thinking": False
        }
    },
    )

    print(f"\nResponse time: {time.time() - start:.2f} seconds")
    print("\nFULL RESPONSE:")
    print(response.model_dump_json(indent=2))

except Exception as error:
    print("\nERROR:", repr(error))

    if hasattr(error, "response"):
        print("ERROR BODY:", error.response.text)
