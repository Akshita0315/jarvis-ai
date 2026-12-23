import 'dart:convert';
import 'dart:io';

/// Weather from Open-Meteo, which is free for personal use and needs no key.
/// Only the name of the place is sent there.
Future<Map<String, Object?>> getWeather(String place) async {
  final client = HttpClient()..connectionTimeout = _patience;
  Future<Map<String, Object?>> get(Uri address) async {
    final response = await (await client.getUrl(address)).close();
    if (response.statusCode != HttpStatus.ok) {
      throw HttpException('status ${response.statusCode}');
    }
    return jsonDecode(await utf8.decodeStream(response))
        as Map<String, Object?>;
  }

  try {
    final found = await get(
      Uri.https('geocoding-api.open-meteo.com', '/v1/search', {
        'name': place,
        'count': '1',
        'language': 'en',
      }),
    ).timeout(_patience);
    final match = (found['results'] as List?)?.firstOrNull as Map?;
    if (match == null) {
      return const {'error': 'No place with that name was found.'};
    }
    final forecast = await get(
      Uri.https('api.open-meteo.com', '/v1/forecast', {
        'latitude': '${match['latitude']}',
        'longitude': '${match['longitude']}',
        'timezone': 'auto',
        'forecast_days': '4',
        'current': 'temperature_2m,apparent_temperature,weather_code',
        'daily':
            'weather_code,temperature_2m_max,temperature_2m_min,'
            'precipitation_probability_max',
      }),
    ).timeout(_patience);
    return readWeather(match, forecast);
  } finally {
    client.close(force: true);
  }
}

/// The parts of Open-Meteo's answers that are worth telling.
Map<String, Object?> readWeather(Map match, Map forecast) {
  final now = forecast['current'] as Map;
  final daily = forecast['daily'] as Map;
  List<Object?> column(String name) => daily[name] as List;
  return {
    'place': [
      for (final key in ['name', 'admin1', 'country'])
        if (match[key] case final String part when part.isNotEmpty) part,
    ].join(', '),
    'now': {
      'celsius': now['temperature_2m'],
      'feels_like': now['apparent_temperature'],
      'sky': _sky(now['weather_code']),
    },
    'days': [
      for (final (index, date) in column('time').indexed)
        {
          'date': date,
          'sky': _sky(column('weather_code')[index]),
          'high': column('temperature_2m_max')[index],
          'low': column('temperature_2m_min')[index],
          'rain_percent': column('precipitation_probability_max')[index],
        },
    ],
  };
}

const _patience = Duration(seconds: 10);

String _sky(Object? code) => _conditions[code] ?? 'unknown';

// https://open-meteo.com/en/docs, "WMO Weather interpretation codes"
const _conditions = {
  0: 'clear',
  1: 'mostly clear',
  2: 'partly cloudy',
  3: 'cloudy',
  45: 'fog',
  48: 'freezing fog',
  51: 'light drizzle',
  53: 'drizzle',
  55: 'heavy drizzle',
  56: 'freezing drizzle',
  57: 'heavy freezing drizzle',
  61: 'light rain',
  63: 'rain',
  65: 'heavy rain',
  66: 'freezing rain',
  67: 'heavy freezing rain',
  71: 'light snow',
  73: 'snow',
  75: 'heavy snow',
  77: 'snow grains',
  80: 'light showers',
  81: 'showers',
  82: 'violent showers',
  85: 'snow showers',
  86: 'heavy snow showers',
  95: 'thunderstorm',
  96: 'thunderstorm with hail',
  99: 'thunderstorm with heavy hail',
};
