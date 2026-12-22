"""Weather from Open-Meteo, which is free for personal use and needs no key.

Only the name of the place is sent there.
"""

import httpx

# https://open-meteo.com/en/docs, "WMO Weather interpretation codes"
CONDITIONS = {
    0: "clear", 1: "mostly clear", 2: "partly cloudy", 3: "cloudy",
    45: "fog", 48: "freezing fog",
    51: "light drizzle", 53: "drizzle", 55: "heavy drizzle",
    56: "freezing drizzle", 57: "heavy freezing drizzle",
    61: "light rain", 63: "rain", 65: "heavy rain",
    66: "freezing rain", 67: "heavy freezing rain",
    71: "light snow", 73: "snow", 75: "heavy snow", 77: "snow grains",
    80: "light showers", 81: "showers", 82: "violent showers",
    85: "snow showers", 86: "heavy snow showers",
    95: "thunderstorm", 96: "thunderstorm with hail",
    99: "thunderstorm with heavy hail",
}


async def get_weather(place, transport=None):
    async with httpx.AsyncClient(timeout=10, transport=transport) as client:
        found = await client.get(
            "https://geocoding-api.open-meteo.com/v1/search",
            params={"name": place, "count": 1, "language": "en"},
        )
        found.raise_for_status()
        matches = found.json().get("results")

        if not matches:
            return {"error": "No place with that name was found."}

        match = matches[0]
        forecast = await client.get(
            "https://api.open-meteo.com/v1/forecast",
            params={
                "latitude": match["latitude"],
                "longitude": match["longitude"],
                "timezone": "auto",
                "forecast_days": 4,
                "current": "temperature_2m,apparent_temperature,weather_code",
                "daily": "weather_code,temperature_2m_max,temperature_2m_min,"
                         "precipitation_probability_max",
            },
        )
        forecast.raise_for_status()

    now, daily = forecast.json()["current"], forecast.json()["daily"]

    return {
        "place": ", ".join(
            match[key] for key in ("name", "admin1", "country") if match.get(key)
        ),
        "now": {
            "celsius": now["temperature_2m"],
            "feels_like": now["apparent_temperature"],
            "sky": CONDITIONS.get(now["weather_code"], "unknown"),
        },
        "days": [
            {
                "date": date,
                "sky": CONDITIONS.get(code, "unknown"),
                "high": high,
                "low": low,
                "rain_percent": rain,
            }
            for date, code, high, low, rain in zip(
                daily["time"],
                daily["weather_code"],
                daily["temperature_2m_max"],
                daily["temperature_2m_min"],
                daily["precipitation_probability_max"],
            )
        ],
    }
