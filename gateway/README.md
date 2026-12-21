# gateway

The proxy players connect to (built from scratch instead of Velocity). It
keeps each player's connection open and routes them to whichever worker owns
the region they're in, including when they cross from one worker to another.
