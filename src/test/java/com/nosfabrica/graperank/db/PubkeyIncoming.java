package com.nosfabrica.graperank.db;

import java.util.List;

public record PubkeyIncoming(List<RelationshipInfo> follows, List<RelationshipInfo> mutes, List<RelationshipInfo> reports) {
}
