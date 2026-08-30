from http.server import BaseHTTPRequestHandler, HTTPServer
import subprocess

# Define the port you want the server to run on
PORT = 5000

class ControlHandler(BaseHTTPRequestHandler):
    def send_cors_headers(self):
        # Allow requests from the DigiPi frontend (CORS)
        self.send_header('Access-Control-Allow-Origin', '*')
        self.send_header('Access-Control-Allow-Methods', 'GET, OPTIONS')
        self.send_header('Access-Control-Allow-Headers', 'Content-Type')

    def do_OPTIONS(self):
        self.send_response(200)
        self.send_cors_headers()
        self.end_headers()

    def do_GET(self):
        path = self.path
        success = False
        
        print(f"Received request: {path}")

        try:
            if path == '/volup':
                # Increase volume by 5%
                subprocess.run(['amixer', '-D', 'pulse', 'sset', 'Master', '5%+'], check=False)
                success = True
            elif path == '/voldown':
                # Decrease volume by 5%
                subprocess.run(['amixer', '-D', 'pulse', 'sset', 'Master', '5%-'], check=False)
                success = True
            elif path == '/play' or path == '/pause' or path == '/playpause':
                # Toggle play/pause using playerctl
                subprocess.run(['playerctl', 'play-pause'], check=False)
                success = True
            
            if success:
                self.send_response(200)
                self.send_cors_headers()
                self.end_headers()
                self.wfile.write(b"Success")
            else:
                self.send_response(404)
                self.send_cors_headers()
                self.end_headers()
                self.wfile.write(b"Endpoint not found")
                
        except Exception as e:
            print(f"Error executing command: {e}")
            self.send_response(500)
            self.send_cors_headers()
            self.end_headers()
            self.wfile.write(str(e).encode())

def run_server():
    server_address = ('0.0.0.0', PORT)
    httpd = HTTPServer(server_address, ControlHandler)
    print(f"Server running on port {PORT}...")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    httpd.server_close()
    print("Server stopped.")

if __name__ == '__main__':
    run_server()
