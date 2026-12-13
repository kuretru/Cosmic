/*
	This file is part of the OdinMS Maple Story Server
    Copyright (C) 2008 Patrick Huy <patrick.huy@frz.cc>
		       Matthias Butz <matze@odinms.de>
		       Jan Christian Meyer <vimes@odinms.de>

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as
    published by the Free Software Foundation version 3 as published by
    the Free Software Foundation. You may not use, modify or distribute
    this program under any other version of the GNU Affero General Public
    License.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/
package client;

import config.YamlConfig;
import tools.DatabaseConnection;
import tools.PacketCreator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

public final class MonsterBook {
    private int specialCard = 0;
    private int normalCard = 0;
    private int bookLevel = 1;
    private final Map<Integer, Integer> accountCards = new LinkedHashMap<>();
    private final Map<Integer, Integer> characterCards = new LinkedHashMap<>();
    private final Map<Integer, Integer> cards;
    private final Lock lock = new ReentrantLock();

    public MonsterBook() {
        cards = YamlConfig.config.server.USE_ACCOUNT_SHARED_MONSTER_BOOK ? accountCards : characterCards;
    }

    public Set<Entry<Integer, Integer>> getCardSet() {
        lock.lock();
        try {
            return new HashSet<>(getCards().entrySet());
        } finally {
            lock.unlock();
        }
    }

    public void addCard(final Client c, final int cardid) {
        c.getPlayer().getMap().broadcastMessage(c.getPlayer(), PacketCreator.showForeignCardEffect(c.getPlayer().getId()), false);

        int qty;
        lock.lock();
        try {
            qty = cards.getOrDefault(cardid, 0);
            characterCards.compute(cardid, (id, count) -> count == null ? 1 : Math.min(5, count + 1));
            accountCards.compute(cardid, (id, count) -> count == null ? 1 : Math.min(5, count + 1));
            if (qty == 0) {
                if (cardid / 1000 >= 2388) {
                    specialCard++;
                } else {
                    normalCard++;
                }
            }
        } finally {
            lock.unlock();
        }

        if (qty < 5) {
            if (qty == 0) {     // leveling system only accounts unique cards
                calculateLevel();
            }

            c.sendPacket(PacketCreator.addCard(false, cardid, qty + 1));
            c.sendPacket(PacketCreator.showGainCard());
        } else {
            c.sendPacket(PacketCreator.addCard(true, cardid, 5));
        }
    }

    private void calculateLevel() {
        lock.lock();
        try {
            int collectionExp = (normalCard + specialCard);

            int level = 0, expToNextlevel = 1;
            do {
                level++;
                expToNextlevel += level * 10;
            } while (collectionExp >= expToNextlevel);

            bookLevel = level;  // thanks IxianMace for noticing book level differing between book UI and character info UI
        } finally {
            lock.unlock();
        }
    }

    public int getBookLevel() {
        lock.lock();
        try {
            return bookLevel;
        } finally {
            lock.unlock();
        }
    }

    public Map<Integer, Integer> getCards() {
        lock.lock();
        try {
            return Collections.unmodifiableMap(new LinkedHashMap<>(cards));
        } finally {
            lock.unlock();
        }
    }

    public int getTotalCards() {
        lock.lock();
        try {
            return specialCard + normalCard;
        } finally {
            lock.unlock();
        }
    }

    public int getNormalCard() {
        lock.lock();
        try {
            return normalCard;
        } finally {
            lock.unlock();
        }
    }

    public int getSpecialCard() {
        lock.lock();
        try {
            return specialCard;
        } finally {
            lock.unlock();
        }
    }

    public void loadCards(int accountid, int charid) throws SQLException {
        lock.lock();
        try (Connection con = DatabaseConnection.getConnection()) {
            Map<Integer, Integer> personal = readCards(con,
                    "SELECT cardid, level FROM monsterbook WHERE charid = ? ORDER BY cardid ASC", charid);
            Map<Integer, Integer> shared = readCards(con,
                    "SELECT cardid, level FROM monsterbook_account WHERE accountid = ? ORDER BY cardid ASC", accountid);
            characterCards.clear();
            characterCards.putAll(personal);
            accountCards.clear();
            accountCards.putAll(shared);
            normalCard = 0;
            specialCard = 0;
            for (int cardid : cards.keySet()) {
                if (cardid / 1000 >= 2388) {
                    specialCard++;
                } else {
                    normalCard++;
                }
            }
            calculateLevel();
        } finally {
            lock.unlock();
        }
    }

    private static Map<Integer, Integer> readCards(Connection con, String query, int ownerId) throws SQLException {
        Map<Integer, Integer> result = new LinkedHashMap<>();
        try (PreparedStatement ps = con.prepareStatement(query)) {
            ps.setInt(1, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.put(rs.getInt("cardid"), Math.clamp(rs.getInt("level"), 1, 5));
                }
            }
        }
        return result;
    }

    public void saveCards(Connection con, int accountId, int chrId) throws SQLException {
        Map<Integer, Integer> personal;
        Map<Integer, Integer> shared;
        lock.lock();
        try {
            personal = new LinkedHashMap<>(characterCards);
            shared = new LinkedHashMap<>(accountCards);
        } finally {
            lock.unlock();
        }
        try (PreparedStatement personalStatement = con.prepareStatement("""
                INSERT INTO monsterbook (charid, cardid, level)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE level = GREATEST(level, ?)
                """);
             PreparedStatement accountStatement = con.prepareStatement("""
                INSERT INTO monsterbook_account (accountid, cardid, level)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE level = GREATEST(level, ?)
                """)) {
            for (Map.Entry<Integer, Integer> entry : personal.entrySet()) {
                personalStatement.setInt(1, chrId);
                personalStatement.setInt(2, entry.getKey());
                personalStatement.setInt(3, entry.getValue());
                personalStatement.setInt(4, entry.getValue());
                personalStatement.addBatch();
            }
            personalStatement.executeBatch();

            for (Map.Entry<Integer, Integer> entry : shared.entrySet()) {
                accountStatement.setInt(1, accountId);
                accountStatement.setInt(2, entry.getKey());
                accountStatement.setInt(3, entry.getValue());
                accountStatement.setInt(4, entry.getValue());
                accountStatement.addBatch();
            }
            accountStatement.executeBatch();
        }
    }

    public static int[] getCardTierSize() {
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM monstercarddata GROUP BY floor(cardid / 1000);", ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY);
             ResultSet rs = ps.executeQuery()) {
            rs.last();
            int[] tierSizes = new int[rs.getRow()];
            rs.beforeFirst();

            while (rs.next()) {
                tierSizes[rs.getRow() - 1] = rs.getInt(1);
            }

            return tierSizes;
        } catch (SQLException e) {
            e.printStackTrace();
            return new int[0];
        }
    }
}
