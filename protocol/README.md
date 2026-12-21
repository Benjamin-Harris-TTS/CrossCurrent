# protocol

The messages sent between the master, the worker servers and the gateway
(region assignments, handoffs, entity transfers, heartbeats).

Every other module depends on this one, so a protocol change updates all of
them in the same commit.
