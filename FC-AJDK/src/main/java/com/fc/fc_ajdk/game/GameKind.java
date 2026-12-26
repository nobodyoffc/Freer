package com.fc.fc_ajdk.game;

/** The games this app knows, by the name messages use. */
public enum GameKind {
    GOMOKU("gomoku", new Gomoku()),
    CHESS("chess", new Chess()),
    XIANGQI("xiangqi", new Xiangqi());

    /** The {@code game} field. */
    public final String id;
    public final BoardGame rules;

    GameKind(String id, BoardGame rules) {
        this.id = id;
        this.rules = rules;
    }

    /** The rules of a game played with pieces, or null for Gomoku. */
    public PieceGame pieces() {
        return rules instanceof PieceGame p ? p : null;
    }

    public static GameKind of(String id) {
        for (GameKind k : values()) if (k.id.equals(id)) return k;
        return null;
    }
}
