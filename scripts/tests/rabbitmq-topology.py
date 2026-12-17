"""AMQP probes for rabbitmq-topology.ps1. Only disposable credentials enter here."""
import json
import re
import sys
import time

import pika

config = json.load(sys.stdin)
host = config["vhost"]
if not re.fullmatch("adv17-[0-9a-f]{32}", host):
    raise ValueError("Expected disposable vhost")

COMMANDS = "documents.processing.commands"
EVENTS = "documents.processing.events"
JOBS = "documents.processing.jobs"
HISTORY = "documents.processing.history"


def connect(role):
    credentials = pika.PlainCredentials(host + "-" + role, config[role])
    return pika.BlockingConnection(pika.ConnectionParameters(
        "rabbitmq", virtual_host=host, credentials=credentials,
        blocked_connection_timeout=10, socket_timeout=5))


def publish(channel, exchange, key):
    channel.confirm_delivery()
    channel.basic_publish(exchange, key, b'{"test":true}',
                          pika.BasicProperties(delivery_mode=2), mandatory=True)


def denied(connection, label, action):
    with connection.channel() as channel:
        try:
            action(channel)
        except pika.exceptions.ChannelClosedByBroker as error:
            if error.reply_code != 403:
                raise
            print("PASS: denied", label)
            return
        raise RuntimeError("Unexpected permission: " + label)


def receive(channel, queue, arguments=None):
    channel.basic_qos(prefetch_count=1)
    deadline = time.monotonic() + 15
    for method, _, body in channel.consume(queue, arguments=arguments,
                                           inactivity_timeout=1):
        if method:
            if body != b'{"test":true}':
                raise ValueError("Unexpected payload")
            channel.basic_ack(method.delivery_tag)
            channel.cancel()
            return
        if time.monotonic() > deadline:
            raise TimeoutError(queue)


with connect("backend") as backend, connect("worker") as worker:
    if config["phase"] == "seed":
        publish(backend.channel(), COMMANDS, "document.process")
        publish(worker.channel(), EVENTS, "document.event")
        print("PASS: both publications confirmed and routed")
    else:
        denied(backend, "backend events", lambda c: publish(c, EVENTS, "document.event"))
        denied(backend, "backend consume", lambda c: c.basic_consume(JOBS, lambda *_: None))
        denied(worker, "worker commands", lambda c: publish(c, COMMANDS, "document.process"))
        for role, connection in (("backend", backend), ("worker", worker)):
            denied(connection, role + " queue create", lambda c: c.queue_declare("probe"))
            denied(connection, role + " queue delete", lambda c: c.queue_delete(JOBS))
            denied(connection, role + " exchange create", lambda c: c.exchange_declare("probe"))
            denied(connection, role + " exchange delete", lambda c: c.exchange_delete(EVENTS))
        receive(worker.channel(), JOBS)
        with connect("worker") as check:
            if check.channel().basic_get(JOBS)[0] is not None:
                raise RuntimeError("Job still available after ACK")
        print("PASS: job survived provisioning, consumed and ACKed")
        for _ in range(2):
            with connect("reader") as reader:
                receive(reader.channel(), HISTORY, {"x-stream-offset": "first"})
        print("PASS: event survived provisioning and replay after ACK")
