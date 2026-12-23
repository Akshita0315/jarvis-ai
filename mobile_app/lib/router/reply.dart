/// What to tell the user after a command.
typedef Reply = ({String text, bool ok});

/// Said when no phrase matches and the language model is not set up.
const notUnderstood =
    'I only know set phrases so far. Add your NVIDIA key in JARVIS, and I can '
    'understand your own words.';
