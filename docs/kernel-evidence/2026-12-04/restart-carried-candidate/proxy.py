"""Scripted model for the T4-KI restart run. Phase 1 plans, proposes and accepts Entry; phase 2 (after the restart)
rejects every evaluation, so Entry can only reach the tree as the candidate carried in the journal."""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import sys
import threading
from urllib.request import Request, urlopen

run = Path(sys.argv[1])
fixture = Path(sys.argv[2])
phase = sys.argv[3]
entry = (fixture / 'Entry.java').read_text()
lock = threading.Lock()

def scripted_answer(prompt):
    goal = 'Current SubGoal: Create Entry' in prompt
    if 'There is currently no active subgoal' in prompt and '(none)' in prompt and '#SubGoalAppend' in prompt and not goal:
        return 'plan', ('PlanRationale: Entry first.\n#SubGoalAppend\n'
                        '- Create Entry in package org.cashbook.ledger with validation and memo normalization.\n'
                        'Criteria:\n* Entry validates account and amount and normalizes a null memo.\n'
                        'Message: Start with Entry.')
    if 'or one or more #delete directives' in prompt.lower() and goal:
        return 'entry proposal', f'```java [src/main/java/org/cashbook/ledger/Entry.java]\n{entry}\n```'
    if 'MutationAcceptanceState: ACCEPTED, REJECTED or NOT_EVALUATED' in prompt:
        accepted = phase == '1' and goal
        mark = '✓' if accepted else '✗'
        checks = [f'[{i}] {mark} {line}' for i, line in re.findall(r'^\[(\d+)\] ✓ or ✗ (.*)$', prompt, re.M)]
        state = 'ACCEPTED' if accepted else 'REJECTED'
        return f'phase {phase} evaluate {state}', '\n'.join([
            f'Score: {0.95 if accepted else 0.2}', f'MutationAcceptanceState: {state}',
            f'GoalProgressState: {"FULFILLED" if accepted else "STAGNATING"}', 'CriteriaCheck:', *checks,
            'Message: ' + ('Entry is in place.' if accepted else 'Scripted rejection after the restart.')])
    return None

class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.headers.get('Transfer-Encoding', '').lower() == 'chunked':
            chunks = []
            while size := int(self.rfile.readline().split(b';', 1)[0].strip(), 16):
                chunks.append(self.rfile.read(size))
                self.rfile.readline()
            self.rfile.readline()
            raw = b''.join(chunks)
        else:
            raw = self.rfile.read(int(self.headers['Content-Length']))
        request = json.loads(raw)
        prompt = '\n'.join(m['content'] for m in request['messages'] if m['role'] == 'user')
        with lock:
            scripted = scripted_answer(prompt)
        if scripted:
            label, response = scripted
            print(label, flush=True)
            result = json.dumps({'choices': [{'index': 0, 'message': {'role': 'assistant', 'content': response},
                                              'finish_reason': 'stop'}]}).encode()
        else:
            print(f'phase {phase} upstream ' + prompt[:80].replace('\n', ' '), flush=True)
            try:
                with urlopen(Request('http://127.0.0.1:11434/v1/chat/completions', data=raw,
                                     headers={'Content-Type': 'application/json'}), timeout=300) as upstream:
                    result = upstream.read()
            except Exception as error:
                self.send_error(502, str(error))
                return
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(result)))
        self.end_headers()
        self.wfile.write(result)

with ThreadingHTTPServer(('127.0.0.1', 0), Handler) as server:
    (run / f'proxy-port-{phase}').write_text(str(server.server_port))
    server.serve_forever()
