#!/usr/bin/env python3
"""Fake Mapillary Graph API for run.sh: answers the two calls of MapillaryClient, never the real API.

Usage: fake_mapillary.py PORT TOKEN

Photos sit on a fixed world grid, so a photo keeps its id and position across searches: a search
returns every grid point in its box (up to `limit`), `image_ids` returns URLs valid for 30 days.
Every 4th photo is a normal photo, the rest are panoramas. A wrong token gets 401 like the real API.
"""
import json
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

# About 330 m north-south, a bit less east-west: no two photos share a ~200 m cell of the pool
GRID_DEGREES = 0.003
LAT_OFFSET = 100_000
LONG_OFFSET = 200_000
URL_DAYS = 30


def image_id(lat_index, long_index):
    return f'{lat_index + LAT_OFFSET}{long_index + LONG_OFFSET:06d}'


def position(imageid):
    lat_index = int(imageid[:-6]) - LAT_OFFSET
    long_index = int(imageid[-6:]) - LONG_OFFSET
    return lat_index, long_index


def search(west, south, east, north, limit):
    images = []
    lat_index = int(south // GRID_DEGREES) + 1
    while lat_index * GRID_DEGREES < north and len(images) < limit:
        long_index = int(west // GRID_DEGREES) + 1
        while long_index * GRID_DEGREES < east and len(images) < limit:
            point = {'type': 'Point', 'coordinates': [long_index * GRID_DEGREES, lat_index * GRID_DEGREES]}
            images.append({
                'id': image_id(lat_index, long_index),
                'computed_geometry': point,
                'geometry': point,
                'creator': {'username': 'fake-photographer', 'id': '1'},
                'is_pano': (lat_index + long_index) % 4 != 0,
                'computed_compass_angle': (lat_index * 37 + long_index * 11) % 360,
            })
            long_index += 1
        lat_index += 1
    return images


def photo_url(imageid):
    position(imageid)
    expires = int(time.time()) + URL_DAYS * 86_400
    return {'id': imageid, 'thumb_2048_url': f'https://fake-mapillary.invalid/{imageid}.jpg?oe={expires:X}'}


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.headers.get('Authorization') != f'OAuth {TOKEN}':
            return self.answer(401, {'error': {'message': 'Invalid OAuth access token', 'code': 190}})
        url = urlparse(self.path)
        if url.path != '/images':
            return self.answer(404, {'error': {'message': 'Unknown path', 'code': 100}})
        query = {key: values[0] for key, values in parse_qs(url.query).items()}
        try:
            if 'bbox' in query:
                west, south, east, north = (float(part) for part in query['bbox'].split(','))
                return self.answer(200, {'data': search(west, south, east, north, int(query.get('limit', 2000)))})
            if 'image_ids' in query:
                data = []
                for imageid in query['image_ids'].split(','):
                    try:
                        data.append(photo_url(imageid))
                    except ValueError:
                        pass
                return self.answer(200, {'data': data})
        except ValueError:
            pass
        self.answer(400, {'error': {'message': 'Invalid parameter', 'code': 100}})

    def answer(self, status, body):
        payload = json.dumps(body).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args):
        pass


if __name__ == '__main__':
    PORT = int(sys.argv[1])
    TOKEN = sys.argv[2]
    ThreadingHTTPServer(('0.0.0.0', PORT), Handler).serve_forever()
