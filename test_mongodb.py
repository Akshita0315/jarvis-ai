from database.connection import test_connection, db

try:
    test_connection()

    result = db["connection_tests"].insert_one({
        "application": "JARVIS",
        "status": "connected"
    })

    print("Test document inserted!")
    print("Document ID:", result.inserted_id)

except Exception as error:
    print("MongoDB connection failed:", error)