import pyttsx3

engine = pyttsx3.init('sapi5')
engine.setProperty('rate', 175)
engine.setProperty('volume', 1.0)

text = "I'm ready to assist! What do you need help with today?"

print("Speaking AI response...")

engine.say(text)
engine.runAndWait()

print("Speech completed.")